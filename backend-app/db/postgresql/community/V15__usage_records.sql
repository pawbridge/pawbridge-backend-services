-- 이용 기록: 화면에서 일어난 이동, 누름, 검색을 한 줄씩 남긴다. IP, 이름, 이메일, User-Agent 원문은 칸 자체가 없다.
-- 앱이 자동으로 적용하지 않는다. DB 소유자가 한 번 실행하고, 앱 계정 권한은 backend-app/README.md의 "이용 기록"을 따른다.
CREATE TABLE pawbridge_community.usage_record (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at timestamptz NOT NULL,
    visitor_hash char(64),
    member_id bigint,
    page_id uuid NOT NULL,
    traffic varchar(12) NOT NULL CHECK (traffic IN ('NORMAL', 'BOT', 'AUTOMATION')),
    device varchar(10) CHECK (device IN ('MOBILE', 'DESKTOP')),
    action varchar(12) NOT NULL CHECK (action IN ('PAGE_VIEW', 'PAGE_LEAVE', 'CLICK', 'SEARCH')),
    page varchar(80) NOT NULL,
    name varchar(40),
    target_type varchar(12),
    target_id varchar(40),
    search_text varchar(100),
    detail jsonb NOT NULL DEFAULT '{}',
    CHECK (traffic = 'BOT' OR visitor_hash IS NOT NULL)
);
CREATE INDEX usage_record_visitor_idx ON pawbridge_community.usage_record (visitor_hash, occurred_at);
CREATE INDEX usage_record_member_idx ON pawbridge_community.usage_record (member_id) WHERE member_id IS NOT NULL;
CREATE INDEX usage_record_occurred_idx ON pawbridge_community.usage_record (occurred_at);

COMMENT ON TABLE pawbridge_community.usage_record IS '이용 기록. 365일 뒤 지운다';
COMMENT ON COLUMN pawbridge_community.usage_record.visitor_hash IS '방문자 쿠키 번호의 HMAC. 이름을 밝힌 로봇은 비운다';
COMMENT ON COLUMN pawbridge_community.usage_record.member_id IS '로그인한 경우의 회원 번호. 회원을 삭제하면 비운다';
COMMENT ON COLUMN pawbridge_community.usage_record.page_id IS '화면 한 번 열 때마다 새로 만드는 번호. 같은 화면에서 일어난 일과 머문 시간을 묶는다';
COMMENT ON COLUMN pawbridge_community.usage_record.page IS '화면 종류(예: /animals/:id). 번호와 쿼리는 넣지 않는다';
COMMENT ON COLUMN pawbridge_community.usage_record.search_text IS '연락처를 가린 검색어';
