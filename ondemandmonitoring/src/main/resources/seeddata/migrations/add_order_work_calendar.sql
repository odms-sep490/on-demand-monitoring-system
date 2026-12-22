CREATE TABLE IF NOT EXISTS order_work_calendars (
 revision bigint PRIMARY KEY CHECK (revision>0),
 actor_id varchar(255) NOT NULL REFERENCES users(id),
 enabled boolean NOT NULL,
 weekdays jsonb NOT NULL CHECK(jsonb_typeof(weekdays)='array' AND jsonb_array_length(weekdays) BETWEEN 1 AND 7),
 opens integer NOT NULL CHECK(opens>=0),
 closes integer NOT NULL CHECK(closes<=1440 AND closes-opens>=60),
 holidays jsonb NOT NULL CHECK(jsonb_typeof(holidays)='array' AND jsonb_array_length(holidays)<=366),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER freeze_work_calendar BEFORE UPDATE OR DELETE ON order_work_calendars
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
ALTER TABLE order_deadline_events
 ADD COLUMN IF NOT EXISTS calendar_revision bigint REFERENCES order_work_calendars(revision),
 ADD COLUMN IF NOT EXISTS extension_minutes integer CHECK(extension_minutes IS NULL OR
    (extension_minutes BETWEEN 1 AND 14400 AND calendar_revision IS NOT NULL AND action='EXTEND'));
