CREATE TABLE IF NOT EXISTS order_scope_offers(
 id uuid PRIMARY KEY,order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 scope_id uuid NOT NULL,checklist_revision bigint NOT NULL,version integer NOT NULL,
 previous_id uuid REFERENCES order_scope_offers(id),draft_id uuid NOT NULL REFERENCES order_manager_proposal_drafts(id),
 draft_version bigint NOT NULL,manager_id varchar(255) NOT NULL REFERENCES users(id),
 fingerprint text NOT NULL,proposed jsonb NOT NULL,issued_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 expires_at timestamptz NOT NULL, UNIQUE(order_id,version),
 FOREIGN KEY(order_id,checklist_revision,scope_id) REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id)
);
CREATE TABLE IF NOT EXISTS order_scope_offer_states(
 offer_id uuid PRIMARY KEY REFERENCES order_scope_offers(id),order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 version bigint NOT NULL DEFAULT 0,state text NOT NULL DEFAULT 'OPEN' CHECK(state IN ('OPEN','WITHDRAWN','CHANGES','CONFIRMED')),
 reason text,closed_at timestamptz
);
CREATE UNIQUE INDEX IF NOT EXISTS one_active_scope_offer ON order_scope_offer_states(order_id) WHERE state='OPEN';
CREATE TABLE IF NOT EXISTS order_scope_offer_replies(
 offer_id uuid NOT NULL REFERENCES order_scope_offers(id),version bigint NOT NULL,actor_id varchar(255) NOT NULL REFERENCES users(id),
 target text NOT NULL,decision text NOT NULL CHECK(decision IN ('ACCEPT','ORIGINAL','CHANGE','ALTERNATIVE','QUESTION','REMOVE')),
 note text NOT NULL,submitted boolean NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),PRIMARY KEY(offer_id,version,target)
);
CREATE TABLE IF NOT EXISTS order_scope_confirmations(
 offer_id uuid PRIMARY KEY REFERENCES order_scope_offers(id),customer_id varchar(255) NOT NULL REFERENCES users(id),
 fingerprint text NOT NULL,statement text NOT NULL,confirmed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER freeze_offer BEFORE UPDATE OR DELETE ON order_scope_offers FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_offer_reply BEFORE UPDATE OR DELETE ON order_scope_offer_replies FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_offer_confirmation BEFORE UPDATE OR DELETE ON order_scope_confirmations FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
