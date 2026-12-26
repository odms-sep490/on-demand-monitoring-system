-- PostgreSQL UTF8. Run outside a transaction before enabling global search on a busy DB.
-- Review existing indexes first. The application also works without pg_trgm.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_orders_customer ON orders (user_id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_mission_order ON missions (order_id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_staff_mission ON mission_staff_assignments (staff_id,mission_id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_device_mission ON mission_device_assignments (device_id,mission_id) WHERE is_current AND released_at IS NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_order_code_prefix ON orders ((translate(normalize(lower(order_code), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) text_pattern_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_order_code_trgm ON orders USING gin ((translate(normalize(lower(order_code), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_address_prefix ON orders ((translate(normalize(lower(address), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) text_pattern_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_address_trgm ON orders USING gin ((translate(normalize(lower(address), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_mission_code_prefix ON missions ((translate(normalize(lower(mission_code), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) text_pattern_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_mission_code_trgm ON missions USING gin ((translate(normalize(lower(mission_code), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_full_name_prefix ON users ((translate(normalize(lower(full_name), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) text_pattern_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_full_name_trgm ON users USING gin ((translate(normalize(lower(full_name), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_email_prefix ON users ((translate(normalize(lower(email), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) text_pattern_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_email_trgm ON users USING gin ((translate(normalize(lower(email), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_device_code_prefix ON devices ((translate(normalize(lower(device_code), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) text_pattern_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_device_code_trgm ON devices USING gin ((translate(normalize(lower(device_code), NFD), U&'\0111\0300\0301\0302\0303\0306\0309\031B\0323','d')) gin_trgm_ops);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_orders_recent ON orders(created_at DESC,id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS gs_missions_recent ON missions(created_at DESC,id);
