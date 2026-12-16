"""원본 DB·업무 프로세스 없이 신규 PostgreSQL에 복원하고 재시작·백업에 기록된 앱 역할 조회를 검사한다."""
import argparse
import dataclasses
import json
import os
from pathlib import Path
import secrets
import shlex
import subprocess

from backup import BackupError, Config, EXTRA_DATABASE, database_proof, emit
from restore import restore_bundle, verify_restored


def command(args, timeout=2400, **kwargs):
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout, **kwargs)
    if result.returncode:
        raise BackupError('isolated drill command failed: ' + args[0])
    return result.stdout


def application_reads(proof):
    """역할별로 다시 조회할 (스키마, 테이블). 2026-10-30 이전 백업은 MSA 역할 자기 스키마의 테이블 이름만 남겼다."""
    if 'role_reads' in proof:
        return {role: [tuple(table) for table in tables] for role, tables in proof['role_reads'].items()}
    return {role: [(role.removesuffix('_app'), table) for table in tables]
            for role, tables in proof['application_reads'].items()}


def owner_reads(target, passwords, manifest):
    """복원한 phoenix 데이터베이스를 그 계정으로 읽어 본다. 서비스 연습의 성패와 무관하게 결과만 돌려준다.

    비밀번호 파일(계정 이름과 같은 파일)이 없으면 'unchecked', 로그인이나 조회가 실패하면 'failed'.
    """
    from psycopg import sql
    credential = passwords / EXTRA_DATABASE
    if not credential.is_file():
        return 'unchecked'
    try:
        owner = dataclasses.replace(target, database=EXTRA_DATABASE, user=EXTRA_DATABASE, password_file=str(credential))
        with owner.connect() as connection:
            for name in manifest['extra'][EXTRA_DATABASE]['tables']:
                schema, table = name.split('.', 1)
                connection.execute(sql.SQL('SELECT 1 FROM ONLY {} LIMIT 1').format(sql.Identifier(schema, table))).fetchall()
    except Exception as exc:
        emit('isolated_drill_extra_failed', database=EXTRA_DATABASE, error_type=type(exc).__name__)
        return 'failed'
    return 'verified'


def run_drill(bundle, identity, workdir, passwords, report):
    os.umask(0o077)
    root, passwords, report = Path(workdir), Path(passwords), Path(report)
    if root.exists() or report.exists():
        raise BackupError('drill requires a new work directory and report')
    manifest = json.loads(command(['age','--decrypt','--identity',str(identity),str(Path(bundle)/'manifest.json.age')],timeout=90))
    # 서비스 DB에서 읽을 테이블이 없는 계정(같은 서버의 다른 데이터베이스만 쓰는 phoenix 등)은 여기서 확인하지 않는다.
    reads = {role: tables for role, tables in application_reads(manifest['proof']).items() if tables}
    if not reads:
        raise BackupError('backup recorded no application role with readable tables')
    if any(not (passwords / role).is_file() for role in reads):
        raise BackupError('a credential file is required for every application role in the backup')
    root.mkdir(mode=0o700)
    socket = root / 'socket'
    if len(str(socket).encode()) > 80:
        raise BackupError('choose a shorter isolated work directory for the Unix socket')
    socket.mkdir()
    data = root / 'data'
    password = root / 'bootstrap-password'
    password.write_text(secrets.token_urlsafe(32))
    target = Config(host=str(socket.resolve()), password_file=str(password), endpoint='', access_key_file='',
                    secret_key_file='', recipient_file='', workdir=str(root))
    command(['initdb','-D',str(data),'--username=postgres','--encoding=UTF8','--locale=C.UTF-8',
             '--auth-local=peer','--auth-host=reject','--pwfile='+str(password)], timeout=90)
    # OS postgres만 관리자 peer 접속; 나머지 앱 역할은 원본 비밀번호로 SCRAM 인증을 검사한다.
    (data/'pg_hba.conf').write_text('local all postgres peer\nlocal all all scram-sha-256\nhost all all 0.0.0.0/0 reject\n')
    control = ['pg_ctl','-D',str(data),'-l',str(root/'postgres.log'),'-w']
    started = False
    try:
        command(control+['-o',"-k "+shlex.quote(str(socket.resolve()))+" -c listen_addresses='' -c shared_buffers=64MB -c max_connections=20",'start'],timeout=90)
        started = True
        evidence = restore_bundle(bundle, identity, target, root/'restore-stage.json')
        command(control+['-m','fast','restart'],timeout=90)
        verify_restored(target, manifest)
        applications = {}
        from psycopg import sql
        for role, tables in reads.items():
            app = dataclasses.replace(target,user=role,password_file=str(passwords/role))
            with app.connect() as connection:
                for schema, table in tables:
                    connection.execute(sql.SQL('SELECT 1 FROM ONLY {} LIMIT 1').format(sql.Identifier(schema,table))).fetchall()
                applications[role] = {'readable_tables':len(tables)}
        with target.connect() as connection:
            columns = connection.execute("""SELECT n.nspname,c.relname,a.attname FROM pg_attribute a
                JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_type t ON t.oid=a.atttypid WHERE c.relkind='r' AND t.typname='vector'
                AND a.attnum>0 AND NOT a.attisdropped ORDER BY n.nspname,c.relname,a.attname""").fetchall()
            vector_checks = 0
            for schema,table,column in columns:
                qualified,identifier = sql.Identifier(schema,table),sql.Identifier(column)
                row = connection.execute(sql.SQL('SELECT {}::text FROM {} WHERE {} IS NOT NULL LIMIT 1').format(identifier,qualified,identifier)).fetchone()
                if row:
                    connection.execute(sql.SQL('SELECT {} FROM {} ORDER BY {} <=> %s::vector LIMIT 1').format(identifier,qualified,identifier),(row[0],)).fetchone()
                    vector_checks += 1
        if evidence['extra_database']['status'] == 'restored':
            evidence['extra_database']['owner_reads'] = owner_reads(target, passwords, manifest)
        evidence.update(restart_verified=True,application_role_reads_verified=True,
                        application_roles=applications,vector_columns_queried=vector_checks)

    finally:
        if started:
            command(['pg_ctl','-D',str(data),'-m','fast','-w','stop'],timeout=90)
    with report.open('x') as out:
        json.dump(evidence,out,indent=2)
    emit('isolated_drill_completed',run=evidence['run'],verified_tables=evidence['verified_tables'],
         applications_verified=len(applications),vector_columns_queried=vector_checks,
         extra_database=evidence['extra_database'])
    return evidence


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    for name in ['directory','identity','workdir','app-password-directory','report']:
        parser.add_argument('--'+name,required=True)
    parser.add_argument('--allow-isolated-restore',action='store_true')
    args=parser.parse_args()
    if not args.allow_isolated_restore:
        parser.error('explicit isolated restore acknowledgement required')
    try:
        run_drill(args.directory,args.identity,args.workdir,args.app_password_directory,args.report)
    except Exception as exc:
        emit('isolated_drill_failed',error_type=type(exc).__name__,
             reason=str(exc) if isinstance(exc,BackupError) else 'isolated drill failed; preserve private evidence')
        raise SystemExit(1)
