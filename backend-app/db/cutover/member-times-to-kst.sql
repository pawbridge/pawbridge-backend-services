-- One-off data conversion for the release that makes the member module store Korean wall-clock time.
-- Apply MANUALLY with a superuser, right AFTER the new image is up. Nothing runs this file automatically:
-- it is deliberately outside every Flyway location and every CI fixture.
--
--   cutover   Korean time the new container started. Older code wrote UTC wall-clock time, so all its values
--             are at or before cutover - 9 hours; the new code only writes values at or after cutover.
--   expected  Leave it out for a dry run: it converts, prints the counts and rolls back. Pass the printed
--             counts to convert for real. Any difference aborts and changes nothing.
--
--   psql -X -v ON_ERROR_STOP=1 -v cutover='YYYY-MM-DD HH:MM:SS' [-v expected='...'] -f member-times-to-kst.sql
--
-- Old values stay in pawbridge_user.kst_cutover_backup, which also blocks a second run.
-- To undo: stop the application, run member-times-to-kst-rollback.sql, start the previous image.
\set ON_ERROR_STOP on
\if :{?expected}
\else
    \set expected ''
\endif

BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '30s';

CREATE TABLE pawbridge_user.kst_cutover_backup (
    table_name text NOT NULL,
    column_name text NOT NULL,
    row_id bigint NOT NULL,
    old_value timestamp(6) NOT NULL,
    new_value timestamp(6) GENERATED ALWAYS AS (old_value + interval '9 hours') STORED,
    cutover timestamp(6) NOT NULL,
    PRIMARY KEY (table_name, column_name, row_id)
);

LOCK TABLE pawbridge_user.users, pawbridge_user.favorites, pawbridge_user.shelter_applications,
    pawbridge_community.posts IN SHARE ROW EXCLUSIVE MODE;

-- Members up to id 11 joined while the server still wrote Korean time, so their created_at is already right.
-- Their updated_at is UTC only if a later change rewrote it.
INSERT INTO pawbridge_user.kst_cutover_backup (table_name, column_name, row_id, old_value, cutover)
SELECT v.table_name, v.column_name, v.row_id, v.value, v.cutover
FROM (
    SELECT 'users', 'created_at', user_id, created_at, :'cutover'::timestamp
    FROM pawbridge_user.users WHERE user_id > 11
    UNION ALL
    SELECT 'users', 'updated_at', user_id, updated_at, :'cutover'::timestamp
    FROM pawbridge_user.users WHERE user_id > 11 OR updated_at IS DISTINCT FROM created_at
    UNION ALL
    SELECT 'favorites', 'created_at', favorite_id, created_at, :'cutover'::timestamp FROM pawbridge_user.favorites
    UNION ALL
    SELECT 'shelter_applications', 'requested_at', id, requested_at, :'cutover'::timestamp
    FROM pawbridge_user.shelter_applications
    UNION ALL
    SELECT 'shelter_applications', 'reviewed_at', id, reviewed_at, :'cutover'::timestamp
    FROM pawbridge_user.shelter_applications
    UNION ALL
    -- Deleted posts left over from the community release, whose image started at this time.
    SELECT 'posts', 'updated_at', post_id, updated_at, timestamp '2026-12-23 10:44:53'
    FROM pawbridge_community.posts WHERE deleted_at IS NOT NULL
    UNION ALL
    SELECT 'posts', 'deleted_at', post_id, deleted_at, timestamp '2026-12-23 10:44:53'
    FROM pawbridge_community.posts
) AS v(table_name, column_name, row_id, value, cutover)
WHERE v.value < v.cutover;

UPDATE pawbridge_user.users t SET created_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('users', 'created_at', t.user_id);
UPDATE pawbridge_user.users t SET updated_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('users', 'updated_at', t.user_id);
UPDATE pawbridge_user.favorites t SET created_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('favorites', 'created_at', t.favorite_id);
UPDATE pawbridge_user.shelter_applications t SET requested_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('shelter_applications', 'requested_at', t.id);
UPDATE pawbridge_user.shelter_applications t SET reviewed_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('shelter_applications', 'reviewed_at', t.id);
UPDATE pawbridge_community.posts t SET updated_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('posts', 'updated_at', t.post_id);
UPDATE pawbridge_community.posts t SET deleted_at = b.new_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id) = ('posts', 'deleted_at', t.post_id);

SELECT coalesce(string_agg(name || '=' || n, ',' ORDER BY name), 'none') AS actual, :'expected' = '' AS dry_run
FROM (SELECT table_name || '.' || column_name AS name, count(*) AS n
      FROM pawbridge_user.kst_cutover_backup GROUP BY 1) AS counts \gset
SELECT set_config('kst.actual', :'actual', true), set_config('kst.expected', :'expected', true),
       set_config('kst.cutover', :'cutover', true) \g /dev/null

DO $$
BEGIN
    IF current_setting('kst.cutover')::timestamp > now() AT TIME ZONE 'Asia/Seoul' THEN
        RAISE EXCEPTION 'cutover % is in the future', current_setting('kst.cutover');
    END IF;
    -- Neither release can have written a value inside the 9 hours before the cutover.
    IF EXISTS (SELECT 1 FROM pawbridge_user.kst_cutover_backup WHERE new_value > cutover) THEN
        RAISE EXCEPTION 'a value lies within 9 hours before the cutover: wrong cutover, or it is already Korean time';
    END IF;
    IF current_setting('kst.expected') NOT IN ('', current_setting('kst.actual')) THEN
        RAISE EXCEPTION 'expected % but found %', current_setting('kst.expected'), current_setting('kst.actual');
    END IF;
END
$$;

\if :dry_run
    ROLLBACK;
    \echo 'DRY RUN, nothing changed. To convert, run again with -v expected=':actual
\else
    COMMIT;
    \echo CONVERTED :actual
\endif
