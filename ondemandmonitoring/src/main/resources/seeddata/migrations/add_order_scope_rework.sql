-- A proposed revision never replaces a submitted scope before a new customer submission.
CREATE TABLE IF NOT EXISTS order_scope_rework (
 offer_id uuid PRIMARY KEY REFERENCES order_scope_offers(id),
 snapshot jsonb NOT NULL CHECK(jsonb_typeof(snapshot)='object' AND octet_length(snapshot::text)<=1048576),
 lineage jsonb NOT NULL CHECK(jsonb_typeof(lineage)='array'),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE IF NOT EXISTS order_scope_rework_drafts (
 offer_id uuid PRIMARY KEY REFERENCES order_scope_rework(offer_id),
 draft_id uuid NOT NULL REFERENCES order_submission_sources(draft_id),
 customer_id varchar(255) NOT NULL REFERENCES users(id),
 offer_version bigint NOT NULL,
 start_version bigint NOT NULL,
 previous_body jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(draft_id,start_version)
);
CREATE TABLE IF NOT EXISTS order_scope_rework_archives(
 offer_id uuid PRIMARY KEY REFERENCES order_scope_rework_drafts(offer_id),
 body jsonb NOT NULL, version bigint NOT NULL, archived_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER freeze_rework_archive BEFORE UPDATE OR DELETE ON order_scope_rework_archives
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE TABLE IF NOT EXISTS order_scope_rework_results (
 offer_id uuid PRIMARY KEY REFERENCES order_scope_rework_drafts(offer_id),
 revision_id uuid UNIQUE NOT NULL REFERENCES order_scope_revisions(id),
 submitted_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER freeze_rework BEFORE UPDATE OR DELETE ON order_scope_rework FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_rework_draft BEFORE UPDATE OR DELETE ON order_scope_rework_drafts FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_rework_result BEFORE UPDATE OR DELETE ON order_scope_rework_results FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE VIEW odms_pending_rework AS
 SELECT v.order_id,v.scope_id,v.offer_id,v.customer_id,d.draft_id
 FROM odms_live_offline_offers v JOIN order_scope_rework_drafts d
 ON d.offer_id=v.offer_id AND d.customer_id=v.customer_id AND d.offer_version=v.version
 JOIN order_submission_sources s ON s.order_id=v.order_id AND s.draft_id=d.draft_id
 JOIN order_drafts a ON a.id=d.draft_id AND a.user_id=v.customer_id AND a.status='ACTIVE'
 AND a.base_scope_revision_id=v.scope_id AND a.version>=d.start_version AND a.expires_at>now()
 WHERE NOT EXISTS(SELECT FROM order_stop_requests WHERE order_id=v.order_id);
