CREATE TABLE IF NOT EXISTS order_delivery_reads(
 delivery_id uuid PRIMARY KEY REFERENCES order_workflow_outbox(id),
 recipient_id varchar(255) NOT NULL REFERENCES users(id),
 read_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER immutable_delivery_read BEFORE UPDATE OR DELETE ON order_delivery_reads
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE INDEX IF NOT EXISTS order_workflow_assigned_stage ON order_workflows(manager_id,stage,order_id);
CREATE INDEX IF NOT EXISTS order_supplement_active_scope ON order_supplement_fields(scope_id,state)
 WHERE state IN ('OPEN','SENT','REVISION');
CREATE OR REPLACE VIEW odms_order_expiry_candidates AS
 SELECT f.id,r.kind,f.size_bytes,f.expires_at FROM order_files f JOIN order_file_rounds r ON r.id=f.round_id
 WHERE r.sealed_at IS NULL AND f.expires_at<now() AND f.state IN ('UPLOADING','VERIFYING')
 AND f.bucket IS NULL AND f.object_key IS NULL AND (f.lease_until IS NULL OR f.lease_until<now());
