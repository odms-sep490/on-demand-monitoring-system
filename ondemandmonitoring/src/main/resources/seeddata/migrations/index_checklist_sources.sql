-- P4-17. Apply after add_checklist_snapshots.sql, outside a transaction.
CREATE INDEX CONCURRENTLY IF NOT EXISTS checklist_sources_by_item
 ON order_checklist_item_sources(scope_id,item_key,application_id) WHERE item_key IS NOT NULL;
