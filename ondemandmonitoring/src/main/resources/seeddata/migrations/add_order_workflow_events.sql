-- P5-04. Events survive receipt expiry. No history is inferred from legacy orders.
CREATE TABLE IF NOT EXISTS order_workflow_events (
 id uuid PRIMARY KEY,
 order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 sequence_no bigint NOT NULL CHECK(sequence_no>0),
 order_version bigint NOT NULL CHECK(order_version>=0),
 event_type varchar(40) NOT NULL,
 visibility varchar(12) NOT NULL CHECK(visibility IN ('PUBLISHED','INTERNAL')),
 stage varchar(40) NOT NULL, order_status varchar(32) NOT NULL,
 occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 scope_revision_id uuid NOT NULL, checklist_revision bigint NOT NULL,
 UNIQUE(order_id,sequence_no),
 FOREIGN KEY(order_id,checklist_revision,scope_revision_id)
    REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id)
);
CREATE TABLE IF NOT EXISTS order_workflow_audit (
 event_id uuid PRIMARY KEY REFERENCES order_workflow_events(id),
 actor_id varchar(255) NOT NULL REFERENCES users(id),
 actor_role varchar(30) NOT NULL, operation_id uuid NOT NULL, correlation_id uuid NOT NULL,
 previous_stage varchar(40), previous_status varchar(32), request_id uuid,
 internal_note text
);
CREATE INDEX IF NOT EXISTS workflow_audit_trace ON order_workflow_audit(correlation_id);
CREATE OR REPLACE TRIGGER immutable_workflow_event BEFORE UPDATE OR DELETE ON order_workflow_events
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER immutable_workflow_audit BEFORE UPDATE OR DELETE ON order_workflow_audit
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE TABLE IF NOT EXISTS order_workflow_outbox (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 event_id uuid NOT NULL REFERENCES order_workflow_events(id),
 recipient_id varchar(255) NOT NULL REFERENCES users(id),
 recipient_role varchar(20) NOT NULL CHECK(recipient_role IN ('CUSTOMER','MANAGER')),
 channel varchar(12) NOT NULL CHECK(channel IN ('IN_APP','EMAIL')),
 milestone varchar(40) NOT NULL,
 state varchar(12) NOT NULL DEFAULT 'PENDING' CHECK(state IN ('PENDING','SENDING','DELIVERED','FAILED','CANCELLED')),
 attempts integer NOT NULL DEFAULT 0 CHECK(attempts>=0),
 next_attempt_at timestamptz NOT NULL DEFAULT now(),
 lease_id uuid, delivered_at timestamptz,
 UNIQUE(event_id,recipient_id,channel,milestone),
 CHECK ((state='SENDING')=(lease_id IS NOT NULL)),
 CHECK ((state='DELIVERED')=(delivered_at IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS workflow_outbox_due ON order_workflow_outbox(channel,next_attempt_at)
 WHERE state IN ('PENDING','SENDING');
CREATE INDEX IF NOT EXISTS workflow_inbox ON order_workflow_outbox(recipient_id,delivered_at DESC)
 WHERE channel='IN_APP' AND state='DELIVERED';

-- A reassignment or role change revokes both queued delivery and subsequent inbox reads.
CREATE OR REPLACE VIEW odms_workflow_delivery AS
 SELECT d.id,d.recipient_id,d.recipient_role,d.channel,d.state,d.delivered_at,e.order_id,e.occurred_at,
        e.sequence_no,e.event_type,coalesce(nullif(o.order_code,''),o.id) AS reference
 FROM order_workflow_outbox d
 JOIN order_workflow_events e ON e.id=d.event_id
 JOIN orders o ON o.id=e.order_id
 JOIN order_workflows w ON w.order_id=o.id
 JOIN users u ON u.id=d.recipient_id AND u.is_active
 JOIN roles r ON r.role_id=u.role_id AND r.code=d.recipient_role AND r.is_active
 WHERE (d.recipient_role='CUSTOMER' AND o.user_id=u.id AND e.visibility='PUBLISHED')
    OR (d.recipient_role='MANAGER' AND w.manager_id=u.id);
