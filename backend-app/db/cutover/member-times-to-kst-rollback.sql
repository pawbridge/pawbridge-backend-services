-- Undoes member-times-to-kst.sql. Apply MANUALLY with a superuser while the application is STOPPED, before the
-- previous image starts: a value the new code writes after this would stay in Korean time.
--
--   psql -X -v ON_ERROR_STOP=1 -f member-times-to-kst-rollback.sql
--
-- Values the new code wrote since the cutover go back to UTC wall-clock time, converted values to their backup.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '30s';
LOCK TABLE pawbridge_user.kst_cutover_backup, pawbridge_user.users, pawbridge_user.favorites,
    pawbridge_user.shelter_applications, pawbridge_community.posts IN SHARE ROW EXCLUSIVE MODE;

SELECT max(cutover) AS cutover FROM pawbridge_user.kst_cutover_backup WHERE table_name <> 'posts' \gset

UPDATE pawbridge_user.users SET created_at = created_at - interval '9 hours' WHERE created_at >= :'cutover';
UPDATE pawbridge_user.users SET updated_at = updated_at - interval '9 hours' WHERE updated_at >= :'cutover';
UPDATE pawbridge_user.favorites SET created_at = created_at - interval '9 hours' WHERE created_at >= :'cutover';
UPDATE pawbridge_user.shelter_applications SET requested_at = requested_at - interval '9 hours'
WHERE requested_at >= :'cutover';
UPDATE pawbridge_user.shelter_applications SET reviewed_at = reviewed_at - interval '9 hours'
WHERE reviewed_at >= :'cutover';

UPDATE pawbridge_user.users t SET created_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value) = ('users', 'created_at', t.user_id, t.created_at);
UPDATE pawbridge_user.users t SET updated_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value) = ('users', 'updated_at', t.user_id, t.updated_at);
UPDATE pawbridge_user.favorites t SET created_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value) = ('favorites', 'created_at', t.favorite_id, t.created_at);
UPDATE pawbridge_user.shelter_applications t SET requested_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value)
    = ('shelter_applications', 'requested_at', t.id, t.requested_at);
UPDATE pawbridge_user.shelter_applications t SET reviewed_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value)
    = ('shelter_applications', 'reviewed_at', t.id, t.reviewed_at);
UPDATE pawbridge_community.posts t SET updated_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value) = ('posts', 'updated_at', t.post_id, t.updated_at);
UPDATE pawbridge_community.posts t SET deleted_at = b.old_value FROM pawbridge_user.kst_cutover_backup b
WHERE (b.table_name, b.column_name, b.row_id, b.new_value) = ('posts', 'deleted_at', t.post_id, t.deleted_at);

-- Everything is back to the state before the conversion, so it may run again later.
DROP TABLE pawbridge_user.kst_cutover_backup;
COMMIT;
\echo ROLLED BACK
