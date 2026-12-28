-- Keep the original confirmation and its schedule link for audit after a visit closes.
ALTER TABLE order_survey_appointments
 ADD COLUMN IF NOT EXISTS replaces_id uuid REFERENCES order_survey_appointments(id),
 ADD COLUMN IF NOT EXISTS change_reason varchar(500),
 ADD COLUMN IF NOT EXISTS departed_at timestamptz,
 ADD COLUMN IF NOT EXISTS started_at timestamptz,
 ADD COLUMN IF NOT EXISTS closed_at timestamptz,
 ADD COLUMN IF NOT EXISTS closed_by varchar(255) REFERENCES users(id),
 ADD COLUMN IF NOT EXISTS close_reason varchar(500),
 ADD COLUMN IF NOT EXISTS outcome text CHECK(outcome IN ('EXPIRED','REPLACED','WITHDRAW','DECLINE','CANCEL','NO_SHOW','INACCESSIBLE','PARTIAL'));
DROP INDEX IF EXISTS one_survey_appointment;
CREATE UNIQUE INDEX IF NOT EXISTS one_survey_proposal ON order_survey_appointments(case_id) WHERE status='OPEN';
CREATE UNIQUE INDEX IF NOT EXISTS one_survey_booking ON order_survey_appointments(case_id) WHERE status='CONFIRMED' AND closed_at IS NULL;
CREATE INDEX IF NOT EXISTS survey_expiry ON order_survey_appointments(expires_at) WHERE status='OPEN';
CREATE INDEX IF NOT EXISTS survey_case_history ON order_survey_appointments(case_id,created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS survey_case_visit ON order_survey_appointments(case_id,id);
CREATE TABLE IF NOT EXISTS order_survey_progress(
 case_id uuid NOT NULL, appointment_id uuid NOT NULL, application_id uuid NOT NULL,
 recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(case_id,application_id),
 FOREIGN KEY(case_id,appointment_id) REFERENCES order_survey_appointments(case_id,id),
 FOREIGN KEY(case_id,application_id) REFERENCES order_survey_targets(case_id,application_id)
);
CREATE OR REPLACE TRIGGER immutable_survey_progress BEFORE UPDATE OR DELETE ON order_survey_progress
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

-- Suppress only obsolete reminders and undelivered prompts of this exact survey visit.
CREATE OR REPLACE FUNCTION odms_stop_survey_reminders() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE order_workflow_outbox d SET state='CANCELLED',lease_id=NULL
 FROM order_workflow_audit a JOIN order_workflow_events e ON e.id=a.event_id
 WHERE d.event_id=a.event_id AND a.request_id=NEW.id AND e.event_type LIKE 'APPOINTMENT_%'
 AND e.order_id=(SELECT order_id FROM order_feasibility_reviews WHERE id=NEW.case_id)
 AND d.state IN ('PENDING','SENDING') AND
 (d.milestone LIKE 'REMINDER%' OR e.event_type IN ('APPOINTMENT_PROPOSE','APPOINTMENT_COUNTER','APPOINTMENT_RESCHEDULE')
 OR (NEW.closed_at IS NOT NULL AND e.event_type IN ('APPOINTMENT_CONFIRM','APPOINTMENT_OFFLINE','APPOINTMENT_DEPART')));
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER stop_survey_reminders AFTER UPDATE ON order_survey_appointments
 FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status OR OLD.closed_at IS DISTINCT FROM NEW.closed_at)
 EXECUTE FUNCTION odms_stop_survey_reminders();
