-- One review per saved version. No enrollment of existing orders.
CREATE UNIQUE INDEX IF NOT EXISTS order_file_round_draft_identity ON order_file_rounds(id,draft_id);
CREATE TABLE IF NOT EXISTS order_preflight (
 draft_id uuid NOT NULL REFERENCES order_drafts(id),
 draft_version bigint NOT NULL CHECK(draft_version>0),
 round_id uuid NOT NULL UNIQUE,
 item_id uuid NOT NULL,
 revision bigint NOT NULL DEFAULT 0 CHECK(revision>=0),
 details jsonb NOT NULL DEFAULT '{"flexible":false,"recurring":false}',
 policy jsonb NOT NULL,
 warnings jsonb NOT NULL DEFAULT '[]',
 confirmed_at timestamptz,
 confirmation_hash char(64),
 reviewed_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(draft_id,draft_version),
 FOREIGN KEY(round_id,draft_id) REFERENCES order_file_rounds(id,draft_id),
 FOREIGN KEY(round_id,item_id) REFERENCES order_file_items(round_id,item_id),
 CHECK ((confirmed_at IS NULL)=(confirmation_hash IS NULL)),
 CHECK(jsonb_typeof(details)='object' AND jsonb_typeof(policy)='object' AND jsonb_typeof(warnings)='array')
);

-- Changes to supporting evidence invalidate the previous confirmation.
CREATE OR REPLACE FUNCTION odms_preflight_evidence_changed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE order_preflight SET confirmation_hash=NULL,confirmed_at=NULL
 WHERE round_id=coalesce(NEW.round_id,OLD.round_id) AND confirmed_at IS NOT NULL;
 RETURN NULL;
END $$;
CREATE OR REPLACE TRIGGER invalidate_preflight AFTER INSERT OR DELETE ON order_file_links
 FOR EACH ROW EXECUTE FUNCTION odms_preflight_evidence_changed();
