-- A customer revision advances the sequence without assigning a manager.
DO $$
DECLARE prior name;
BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_workflows'::regclass
                AND conname='workflow_pending_revisions') THEN
   SELECT conname INTO STRICT prior FROM pg_constraint WHERE conrelid='order_workflows'::regclass
    AND contype='c' AND pg_get_constraintdef(oid) LIKE '%SUBMITTED%'
    AND pg_get_constraintdef(oid) LIKE '%workflow_version%' AND pg_get_constraintdef(oid) LIKE '%manager_id%';
   EXECUTE format('ALTER TABLE order_workflows DROP CONSTRAINT %I',prior);
   ALTER TABLE order_workflows ADD CONSTRAINT workflow_pending_revisions CHECK (
     (stage='SUBMITTED' AND manager_id IS NULL)
     OR (stage<>'SUBMITTED' AND workflow_version>0 AND (manager_id IS NOT NULL OR stage='FINISHED')));
 END IF;
END $$;

-- The source mapping is one-to-one. Later edits append receipts, never replace the first one.
CREATE TABLE IF NOT EXISTS order_submission_sources(
 draft_id uuid PRIMARY KEY REFERENCES order_drafts(id),
 order_id varchar(255) NOT NULL UNIQUE REFERENCES order_workflows(order_id),
 UNIQUE(draft_id,order_id)
);
CREATE TABLE IF NOT EXISTS order_submission_receipts(
 draft_id uuid NOT NULL, draft_version bigint NOT NULL, order_id varchar(255) NOT NULL,
 scope_id uuid NOT NULL UNIQUE, checklist_revision bigint NOT NULL,
 actor_id varchar(255) NOT NULL REFERENCES users(id),
 operation_id uuid NOT NULL, request_hash char(64) NOT NULL,
 snapshot jsonb NOT NULL, submitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(actor_id,operation_id), UNIQUE(draft_id,draft_version),
 FOREIGN KEY(draft_id,order_id) REFERENCES order_submission_sources(draft_id,order_id),
 FOREIGN KEY(draft_id,draft_version) REFERENCES order_preflight(draft_id,draft_version),
 FOREIGN KEY(order_id,checklist_revision,scope_id)
   REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id)
);
CREATE OR REPLACE FUNCTION odms_keep_submission() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 RAISE EXCEPTION 'Submitted snapshot is immutable' USING ERRCODE='23514';
END $$;
CREATE OR REPLACE TRIGGER keep_submission BEFORE UPDATE OR DELETE ON order_submission_receipts
 FOR EACH ROW EXECUTE FUNCTION odms_keep_submission();
CREATE OR REPLACE TRIGGER keep_submission_source BEFORE UPDATE OR DELETE ON order_submission_sources
 FOR EACH ROW EXECUTE FUNCTION odms_keep_submission();
