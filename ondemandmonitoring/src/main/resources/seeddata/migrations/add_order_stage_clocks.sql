ALTER TABLE order_work_calendars ADD COLUMN IF NOT EXISTS stage_minutes jsonb NOT NULL DEFAULT '{}'::jsonb
 CHECK(jsonb_typeof(stage_minutes)='object');
CREATE TABLE IF NOT EXISTS order_stage_clocks(
 order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 workflow_version bigint NOT NULL,
 stage text NOT NULL CHECK(stage IN ('SUBMITTED','INITIAL_REVIEW','FEASIBILITY_REVIEW','SURVEY','SCOPE_PREPARATION','SCOPE_CONFIRMATION')),
 calendar_revision bigint NOT NULL REFERENCES order_work_calendars(revision),
 minutes integer NOT NULL CHECK(minutes BETWEEN 1 AND 14400),
 started_at timestamptz NOT NULL,due_at timestamptz NOT NULL CHECK(due_at>started_at),
 PRIMARY KEY(order_id,workflow_version)
);
CREATE OR REPLACE TRIGGER freeze_stage_clocks BEFORE UPDATE OR DELETE ON order_stage_clocks
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE TABLE IF NOT EXISTS order_stage_escalations(
 order_id varchar(255) NOT NULL,clock_version bigint NOT NULL,revision bigint NOT NULL,
 due_at timestamptz NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(order_id,clock_version,revision),
 FOREIGN KEY(order_id,clock_version) REFERENCES order_stage_clocks(order_id,workflow_version)
);
CREATE OR REPLACE TRIGGER freeze_stage_escalation BEFORE UPDATE OR DELETE ON order_stage_escalations
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE VIEW odms_overdue_stages AS
 SELECT d.order_id,w.stage_clock_version clock_version,d.workflow_version,d.revision,d.due_at,w.stage
 FROM order_workflows w JOIN odms_workflow_deadlines d USING(order_id,workflow_version)
 JOIN order_stage_clocks c ON c.order_id=w.order_id AND c.workflow_version=w.stage_clock_version AND c.stage=w.stage
 WHERE d.review_at IS NULL AND NOT d.pending AND d.due_at<=now();
