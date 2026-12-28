-- No policy row is installed by migration. A worker needs both a runtime switch and an approved policy.
CREATE TABLE IF NOT EXISTS order_lifecycle_policies(
 revision bigint PRIMARY KEY CHECK(revision>0),
 actor_id varchar(255) NOT NULL REFERENCES users(id),
 effective_at timestamptz NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 retention boolean NOT NULL,
 auto_closure boolean NOT NULL,
 grace_days integer NOT NULL CHECK(grace_days BETWEEN 7 AND 90),
 reason text NOT NULL CHECK(length(trim(reason)) BETWEEN 1 AND 500)
);
CREATE OR REPLACE TRIGGER freeze_lifecycle_policy BEFORE UPDATE OR DELETE ON order_lifecycle_policies
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE VIEW odms_lifecycle_policy AS
 SELECT p.* FROM (SELECT * FROM order_lifecycle_policies WHERE effective_at<=now() ORDER BY revision DESC LIMIT 1) p
 JOIN users u ON u.id=p.actor_id AND u.is_active JOIN roles r ON r.role_id=u.role_id AND r.is_active AND r.code='ADMIN';

-- Only an unanswered, delivered and acknowledged proposal can time out.
CREATE OR REPLACE VIEW odms_unanswered_proposals AS
 SELECT w.order_id,w.workflow_version,w.request_id,d.due_at,e.id event_id,rd.read_at
 FROM order_workflows w JOIN odms_workflow_deadlines d USING(order_id,workflow_version)
 JOIN orders o ON o.id=w.order_id AND o.order_status='UNDER_REVIEW' AND o.service_model='OBJECT_SERVICES'
 JOIN order_scope_heads h ON h.order_id=w.order_id
 JOIN order_scope_offers p ON p.id=w.request_id AND p.scope_id=h.current_id AND p.manager_id=w.manager_id
 JOIN order_scope_offer_states st ON st.offer_id=p.id AND st.state='OPEN' AND st.version=0
 JOIN order_workflow_events e ON e.order_id=w.order_id AND e.sequence_no=w.workflow_version+1
  AND e.event_type='SEND_PROPOSAL' AND e.visibility='PUBLISHED'
 JOIN order_workflow_outbox q ON q.event_id=e.id AND q.milestone='SLA:'||d.revision||':OVERDUE'
  AND q.recipient_id=o.user_id AND q.channel='IN_APP' AND q.state='DELIVERED'
 JOIN order_delivery_reads rd ON rd.delivery_id=q.id AND rd.recipient_id=q.recipient_id
 WHERE w.stage='WAITING_CUSTOMER_RESPONSE' AND w.request_kind='PROPOSAL'
 AND d.due_at<now() AND NOT d.pending AND d.review_at IS NULL
 AND NOT EXISTS(SELECT FROM order_scope_offer_replies WHERE offer_id=p.id)
 AND NOT EXISTS(SELECT FROM order_scope_rework WHERE offer_id=p.id)
 AND NOT EXISTS(SELECT FROM order_offline_confirmations WHERE offer_id=p.id)
 AND NOT EXISTS(SELECT FROM order_stop_requests WHERE order_id=w.order_id)
 AND NOT EXISTS(SELECT FROM order_manager_transfers WHERE order_id=w.order_id AND status='OPEN')
 AND NOT EXISTS(SELECT FROM order_workflow_outbox WHERE event_id=e.id AND state IN ('PENDING','SENDING','FAILED'))
 AND NOT EXISTS(SELECT FROM order_supplement_fields WHERE order_id=w.order_id AND state IN ('OPEN','SENT'))
 AND NOT EXISTS(SELECT FROM order_survey_cases c JOIN order_survey_appointments a ON a.case_id=c.id
   WHERE c.scope_id=h.current_id AND a.status IN ('OPEN','CONFIRMED') AND a.closed_at IS NULL);

CREATE TABLE IF NOT EXISTS order_lifecycle_audit(
 action text NOT NULL CHECK(action IN ('UPLOAD_EXPIRY','TIMEOUT')),
 target text NOT NULL, revision bigint NOT NULL REFERENCES order_lifecycle_policies(revision),
 occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),PRIMARY KEY(action,target)
);
CREATE OR REPLACE TRIGGER freeze_lifecycle_audit BEFORE UPDATE OR DELETE ON order_lifecycle_audit
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
