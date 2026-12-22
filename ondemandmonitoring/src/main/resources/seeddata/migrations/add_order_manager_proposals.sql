CREATE TABLE IF NOT EXISTS order_manager_proposal_drafts(
 id uuid PRIMARY KEY,order_id varchar(255) NOT NULL,scope_id uuid NOT NULL,checklist_revision bigint NOT NULL,
 purpose text NOT NULL DEFAULT 'PRE_QUOTE' CHECK(purpose='PRE_QUOTE'), version bigint NOT NULL DEFAULT 0,
 impact text NOT NULL CHECK(impact IN ('INTERNAL','NORMALIZATION','MATERIAL','BLOCKING')),
 body jsonb NOT NULL, actor_id varchar(255) NOT NULL REFERENCES users(id),updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 restored_from uuid REFERENCES order_manager_proposal_drafts(id),superseded_at timestamptz,
 FOREIGN KEY(order_id,checklist_revision,scope_id) REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS active_scope_proposal ON order_manager_proposal_drafts(order_id,scope_id) WHERE superseded_at IS NULL;
CREATE TABLE IF NOT EXISTS order_manager_proposal_checkpoints(
 draft_id uuid NOT NULL REFERENCES order_manager_proposal_drafts(id),version bigint NOT NULL,
 body jsonb NOT NULL,actor_id varchar(255) NOT NULL REFERENCES users(id),created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(draft_id,version)
);
