-- Independent of submitted orders and their lifecycle.
CREATE TABLE IF NOT EXISTS order_drafts (
 id uuid PRIMARY KEY,
 user_id varchar(255) NOT NULL,
 order_id varchar(255),
 base_scope_revision_id uuid,
 version bigint NOT NULL CHECK (version > 0),
 schema_version integer NOT NULL DEFAULT 1,
 status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK(status IN ('ACTIVE','EXPIRED','DISCARDED','CONVERTED')),
 body jsonb NOT NULL CHECK (body ? 'objects' AND body ? 'step' AND jsonb_typeof(body->'objects')='array' AND body->>'step' IN ('OBJECTS','READY')),
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 expires_at timestamptz NOT NULL DEFAULT now()+interval '30 days'
);
CREATE INDEX IF NOT EXISTS order_drafts_owner_active ON order_drafts(user_id,updated_at DESC) WHERE status='ACTIVE';
CREATE INDEX IF NOT EXISTS order_drafts_expiration ON order_drafts(expires_at) WHERE status='ACTIVE';

-- Transient sessions can resume in the same tab for 30 minutes after activity. Preserve existing revision and legacy rows.
ALTER TABLE order_drafts ADD COLUMN IF NOT EXISTS transient_session boolean NOT NULL DEFAULT false;
CREATE OR REPLACE FUNCTION odms_session_expiry() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.transient_session AND NEW.status='ACTIVE' THEN
   NEW.expires_at := now()+interval '30 minutes';
 END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER order_session_expiry BEFORE UPDATE ON order_drafts
 FOR EACH ROW WHEN (NEW.transient_session) EXECUTE FUNCTION odms_session_expiry();
