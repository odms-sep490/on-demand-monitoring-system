-- Signed scans are isolated from survey and supplement attachments.
ALTER TABLE order_file_rounds DROP CONSTRAINT IF EXISTS order_file_rounds_kind_check;
ALTER TABLE order_file_rounds ADD CONSTRAINT order_file_rounds_kind_check
 CHECK(kind IN ('DRAFT','SUPPLEMENT','SURVEY','CONFIRMATION'));

CREATE TABLE IF NOT EXISTS order_offline_confirmations(
 round_id uuid PRIMARY KEY REFERENCES order_file_rounds(id),
 offer_id uuid NOT NULL REFERENCES order_scope_offers(id),
 offer_version bigint NOT NULL CHECK(offer_version>=0),
 manager_id varchar(255) NOT NULL REFERENCES users(id),
 customer_id varchar(255) NOT NULL REFERENCES users(id),
 opened_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK(manager_id<>customer_id)
);
CREATE INDEX IF NOT EXISTS offline_offer_idx ON order_offline_confirmations(offer_id,offer_version);
CREATE TABLE IF NOT EXISTS order_signed_scans(
 round_id uuid PRIMARY KEY REFERENCES order_offline_confirmations(round_id),
 file_id uuid NOT NULL UNIQUE,
 signed_at timestamptz NOT NULL,
 submitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK(signed_at<=submitted_at),
 FOREIGN KEY(round_id,file_id) REFERENCES order_files(round_id,id)
);
CREATE TABLE IF NOT EXISTS order_scan_reviews(
 round_id uuid PRIMARY KEY REFERENCES order_signed_scans(round_id),
 reviewer_id varchar(255) NOT NULL REFERENCES users(id),
 approved boolean NOT NULL,
 reason text NOT NULL CHECK(length(trim(reason)) BETWEEN 1 AND 500),
 reviewed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER freeze_offline BEFORE UPDATE OR DELETE ON order_offline_confirmations FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_scan BEFORE UPDATE OR DELETE ON order_signed_scans FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_scan_review BEFORE UPDATE OR DELETE ON order_scan_reviews FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE VIEW odms_live_offline_offers AS
 SELECT p.order_id,p.id AS offer_id,p.scope_id,p.version AS number,p.fingerprint,p.issued_at,p.proposed,
        s.version,w.manager_id,o.user_id AS customer_id
 FROM order_scope_offers p JOIN order_scope_offer_states s ON s.offer_id=p.id
 JOIN order_workflows w ON w.order_id=p.order_id AND w.request_id=p.id AND w.request_kind='PROPOSAL'
 JOIN order_scope_heads h ON h.order_id=p.order_id AND h.current_id=p.scope_id
 JOIN orders o ON o.id=p.order_id AND o.checklist_revision=p.checklist_revision
 JOIN users u ON u.id=o.user_id AND u.is_active JOIN roles r ON r.role_id=u.role_id AND r.is_active AND r.code='CUSTOMER'
 LEFT JOIN odms_workflow_deadlines d ON d.order_id=p.order_id AND d.request_id=p.id
 WHERE s.state='OPEN' AND w.stage='WAITING_CUSTOMER_RESPONSE' AND d.review_at IS NULL
 AND coalesce(d.due_at,p.expires_at)>clock_timestamp()
 AND p.review_version=(SELECT coalesce(max(version),0) FROM order_checklist_review_events WHERE scope_id=p.scope_id);
