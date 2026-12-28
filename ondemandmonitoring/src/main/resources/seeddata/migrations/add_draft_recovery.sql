-- M03b. One pre-change body per active service draft. No order history.
CREATE TABLE IF NOT EXISTS order_draft_recovery_points (
 draft_id uuid PRIMARY KEY REFERENCES order_drafts(id) ON DELETE CASCADE,
 base_version bigint NOT NULL CHECK(base_version>0),
 result_version bigint NOT NULL CHECK(result_version=base_version+1),
 operation_type text NOT NULL,
 schema_version integer NOT NULL CHECK(schema_version=2),
 body jsonb NOT NULL CHECK(body->>'schemaVersion'='2'),
 conversions jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 expires_at timestamptz NOT NULL CHECK(expires_at>created_at AND expires_at<=created_at+interval '24 hours')
);
CREATE INDEX IF NOT EXISTS draft_recovery_expiry ON order_draft_recovery_points(expires_at);
CREATE INDEX IF NOT EXISTS draft_recovery_owner ON order_drafts(user_id,id) WHERE status='ACTIVE';
CREATE TABLE IF NOT EXISTS order_draft_recovery_files (
 draft_id uuid REFERENCES order_draft_recovery_points(draft_id) ON DELETE CASCADE,
 file_id uuid NOT NULL,
 PRIMARY KEY(draft_id,file_id),
 FOREIGN KEY(draft_id,file_id) REFERENCES order_draft_references(draft_id,file_id) ON DELETE RESTRICT
);
CREATE INDEX IF NOT EXISTS draft_recovery_file ON order_draft_recovery_files(file_id);
-- Only the most recent apply can be replayed, and only at its resulting version.
CREATE TABLE IF NOT EXISTS order_draft_change_receipts (
 draft_id uuid PRIMARY KEY REFERENCES order_drafts(id) ON DELETE CASCADE,
 operation_id uuid NOT NULL,
 fingerprint text NOT NULL,
 result_version bigint NOT NULL
);
