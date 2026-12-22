CREATE TABLE IF NOT EXISTS order_survey_policy(
 version bigint PRIMARY KEY, coverage int NOT NULL CHECK(coverage BETWEEN 80 AND 100),
 age_days int NOT NULL CHECK(age_days BETWEEN 1 AND 365),
 travel_minutes int NOT NULL CHECK(travel_minutes BETWEEN 0 AND 180),
 waiver boolean NOT NULL, actor_id varchar(255) REFERENCES users(id), created_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO order_survey_policy(version,coverage,age_days,travel_minutes,waiver)
VALUES(0,100,90,30,false) ON CONFLICT DO NOTHING;

-- Only the report finalization step can provide an original survey observation.
CREATE TABLE IF NOT EXISTS order_survey_report_revisions(
 id uuid PRIMARY KEY, case_id uuid NOT NULL REFERENCES order_survey_cases(id),
 revision integer NOT NULL CHECK(revision>0), surveyed_on date NOT NULL, valid_until date NOT NULL,
 finalized_at timestamptz NOT NULL, revoked_at timestamptz,
 UNIQUE(case_id,revision), UNIQUE(id,case_id), CHECK(valid_until>=surveyed_on)
);
CREATE TABLE IF NOT EXISTS order_survey_report_coverage(
 report_id uuid NOT NULL, case_id uuid NOT NULL, application_id uuid NOT NULL,
 PRIMARY KEY(report_id,application_id),
 FOREIGN KEY(report_id,case_id) REFERENCES order_survey_report_revisions(id,case_id),
 FOREIGN KEY(case_id,application_id) REFERENCES order_survey_targets(case_id,application_id)
);
ALTER TABLE order_survey_cases ADD COLUMN IF NOT EXISTS policy_version bigint REFERENCES order_survey_policy(version);
ALTER TABLE order_survey_targets ADD COLUMN IF NOT EXISTS report_id uuid;
ALTER TABLE order_survey_targets ADD COLUMN IF NOT EXISTS source_application uuid;
ALTER TABLE order_survey_targets ADD COLUMN IF NOT EXISTS effective_until date;
ALTER TABLE order_survey_targets DROP CONSTRAINT IF EXISTS order_survey_targets_decision_check;
ALTER TABLE order_survey_targets ADD CONSTRAINT order_survey_targets_decision_check CHECK(
 (decision IN ('REQUIRED','RECOMMENDED') AND report_id IS NULL AND source_application IS NULL AND effective_until IS NULL)
 OR (decision IN ('WAIVED','REUSED') AND report_id IS NOT NULL AND source_application IS NOT NULL AND effective_until IS NOT NULL));
DO $$ BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conname='survey_original_report' AND conrelid='order_survey_targets'::regclass) THEN
  ALTER TABLE order_survey_targets ADD CONSTRAINT survey_original_report FOREIGN KEY(report_id,source_application)
    REFERENCES order_survey_report_coverage(report_id,application_id);
 END IF;
END $$;

CREATE TABLE IF NOT EXISTS order_survey_appointments(
 id uuid PRIMARY KEY, case_id uuid NOT NULL REFERENCES order_survey_cases(id),
 previous_id uuid REFERENCES order_survey_appointments(id), manager_id varchar(255) NOT NULL REFERENCES users(id),
 proposer varchar(255) NOT NULL REFERENCES users(id), created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 expires_at timestamptz NOT NULL, contact varchar(150) NOT NULL, location varchar(300) NOT NULL,
 instructions varchar(500) NOT NULL, status text NOT NULL CHECK(status IN ('OPEN','REPLACED','CONFIRMED')),
 confirmed_by varchar(255) REFERENCES users(id),confirmed_at timestamptz, evidence varchar(500),
 schedule_id varchar(255) UNIQUE REFERENCES user_schedules(id),
 CHECK((status='CONFIRMED')=(schedule_id IS NOT NULL AND confirmed_by IS NOT NULL AND confirmed_at IS NOT NULL))
);
DO $$ BEGIN
 IF to_regclass('one_survey_booking') IS NULL THEN
  CREATE UNIQUE INDEX IF NOT EXISTS one_survey_appointment ON order_survey_appointments(case_id) WHERE status IN ('OPEN','CONFIRMED');
 END IF;
END $$;
CREATE INDEX IF NOT EXISTS survey_manager_calendar ON order_survey_appointments(manager_id,status);
CREATE TABLE IF NOT EXISTS order_survey_slots(
 appointment_id uuid NOT NULL REFERENCES order_survey_appointments(id),position int NOT NULL CHECK(position BETWEEN 1 AND 3),
 starts_at timestamptz NOT NULL,ends_at timestamptz NOT NULL, chosen boolean NOT NULL DEFAULT false,
 PRIMARY KEY(appointment_id,position), CHECK(ends_at>starts_at)
);
CREATE UNIQUE INDEX IF NOT EXISTS one_survey_choice ON order_survey_slots(appointment_id) WHERE chosen;
CREATE INDEX IF NOT EXISTS survey_slot_time ON order_survey_slots(starts_at,ends_at);
CREATE OR REPLACE TRIGGER immutable_survey_policy BEFORE UPDATE OR DELETE ON order_survey_policy
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER immutable_report_coverage BEFORE UPDATE OR DELETE ON order_survey_report_coverage
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE FUNCTION odms_protect_survey_revision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='UPDATE' AND OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL
    AND (to_jsonb(NEW)-'revoked_at')=(to_jsonb(OLD)-'revoked_at') THEN RETURN NEW; END IF;
 RAISE EXCEPTION 'A finalized survey requires a new revision' USING ERRCODE='23514';
END $$;
CREATE OR REPLACE TRIGGER immutable_survey_revision BEFORE UPDATE OR DELETE ON order_survey_report_revisions
 FOR EACH ROW EXECUTE FUNCTION odms_protect_survey_revision();
