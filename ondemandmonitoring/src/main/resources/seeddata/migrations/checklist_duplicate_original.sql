-- Apply before deployment when Hibernate schema updates are disabled.
-- Existing duplicate classifications need Manager review; never infer their original automatically.
ALTER TABLE order_checklist_items ADD COLUMN IF NOT EXISTS duplicate_of_item_id varchar(36);
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_checklist_duplicate_original') THEN
        ALTER TABLE order_checklist_items ADD CONSTRAINT fk_checklist_duplicate_original
            FOREIGN KEY (duplicate_of_item_id) REFERENCES order_checklist_items(id);
    END IF;
END $$;
CREATE INDEX IF NOT EXISTS ix_checklist_duplicate_original ON order_checklist_items(duplicate_of_item_id);
