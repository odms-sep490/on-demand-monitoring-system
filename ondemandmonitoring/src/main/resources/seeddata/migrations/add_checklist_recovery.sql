ALTER TABLE order_draft_recovery_points ADD COLUMN IF NOT EXISTS compact boolean NOT NULL DEFAULT false;
CREATE TABLE IF NOT EXISTS checklist_change_receipts (
 draft_id uuid NOT NULL REFERENCES order_drafts(id) ON DELETE CASCADE,
 operation_id uuid NOT NULL,
 fingerprint text NOT NULL,
 result_version bigint NOT NULL CHECK (result_version>0),
 expires_at timestamptz NOT NULL DEFAULT now()+interval '24 hours',
 PRIMARY KEY(draft_id,operation_id)
);
CREATE INDEX IF NOT EXISTS checklist_receipt_expiry ON checklist_change_receipts(expires_at);
