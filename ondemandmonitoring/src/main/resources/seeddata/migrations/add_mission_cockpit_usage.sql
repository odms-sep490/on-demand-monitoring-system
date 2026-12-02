ALTER TABLE missions ADD COLUMN IF NOT EXISTS cockpit_usage_started_at TIMESTAMPTZ;
ALTER TABLE missions ADD COLUMN IF NOT EXISTS cockpit_usage_ended_at TIMESTAMPTZ;
