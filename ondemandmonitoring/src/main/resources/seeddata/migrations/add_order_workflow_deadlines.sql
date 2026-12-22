-- For scheduled stages, same-stage edits retain the clock that began the obligation.
CREATE TABLE IF NOT EXISTS order_deadline_events(
 order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),workflow_version bigint NOT NULL,
 revision bigint NOT NULL,actor_id varchar(255) NOT NULL REFERENCES users(id),action text NOT NULL
 CHECK(action IN ('REQUEST','EXTEND','DECLINE','HOLD','RESUME')),
 due_at timestamptz NOT NULL, remaining_seconds bigint NOT NULL,review_at timestamptz,
 pending boolean NOT NULL,reason text NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(order_id,workflow_version,revision)
);
CREATE OR REPLACE TRIGGER freeze_deadline_events BEFORE UPDATE OR DELETE ON order_deadline_events
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE VIEW odms_workflow_deadlines AS
 SELECT w.order_id,w.workflow_version,w.manager_id,o.user_id,w.stage,w.entered_at,w.request_id,
    CASE WHEN w.stage='WAITING_CUSTOMER_RESPONSE' THEN 'CUSTOMER' WHEN w.manager_id IS NULL THEN 'ADMIN' ELSE 'MANAGER' END responsible,
    coalesce(d.revision,0) revision,coalesce(d.due_at,w.due_at) due_at,d.review_at,
    coalesce(d.pending,false) pending,d.remaining_seconds,d.reason,d.action
 FROM order_workflows w JOIN orders o ON o.id=w.order_id
 LEFT JOIN LATERAL (SELECT * FROM order_deadline_events a WHERE a.order_id=w.order_id AND a.workflow_version=coalesce(w.stage_clock_version,w.workflow_version)
   ORDER BY a.revision DESC LIMIT 1) d ON true
 WHERE w.stage NOT IN ('FINISHED','READY_FOR_QUOTATION');
CREATE INDEX IF NOT EXISTS order_deadline_due ON order_workflows(due_at,order_id) WHERE due_at IS NOT NULL;
CREATE TABLE IF NOT EXISTS order_deadline_alerts(
 order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),workflow_version bigint NOT NULL,revision bigint NOT NULL,
 milestone text NOT NULL CHECK(milestone IN ('DUE_SOON','OVERDUE','UNASSIGNED','REVIEW_HOLD','EXTENSION','FAILED_DELIVERY','TRANSFER')),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), PRIMARY KEY(order_id,workflow_version,revision,milestone)
);
CREATE OR REPLACE VIEW odms_deadline_candidates AS
 SELECT d.*,CASE
   WHEN d.pending THEN 'EXTENSION'
   WHEN d.review_at IS NOT NULL THEN CASE WHEN d.review_at<=now() THEN 'REVIEW_HOLD' END
   WHEN d.manager_id IS NULL AND d.entered_at<now()-interval '24 hours'
     AND NOT EXISTS(SELECT FROM order_workflows w WHERE w.order_id=d.order_id AND w.stage_clock_version IS NOT NULL) THEN 'UNASSIGNED'
   WHEN d.due_at<=now() THEN 'OVERDUE'
   WHEN d.due_at<=now()+interval '24 hours' THEN 'DUE_SOON'
   WHEN EXISTS(SELECT FROM order_manager_transfers t WHERE t.order_id=d.order_id AND t.status='OPEN' AND t.requested_at<now()-interval '24 hours') THEN 'TRANSFER'
   WHEN EXISTS(SELECT FROM order_workflow_events e JOIN order_workflow_outbox q ON e.id=q.event_id
     WHERE e.order_id=d.order_id AND e.sequence_no=d.workflow_version+1 AND q.state='FAILED') THEN 'FAILED_DELIVERY'
 END milestone FROM odms_workflow_deadlines d;
