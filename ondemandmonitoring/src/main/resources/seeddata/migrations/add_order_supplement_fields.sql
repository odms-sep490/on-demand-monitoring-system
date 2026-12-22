CREATE TABLE IF NOT EXISTS order_supplement_rounds(
 id uuid PRIMARY KEY, order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 scope_id uuid NOT NULL, number integer NOT NULL CHECK(number>0), manager_id varchar(255) NOT NULL REFERENCES users(id),
 due_at timestamptz NOT NULL, issued_at timestamptz NOT NULL DEFAULT now(), explanation text NOT NULL,
 UNIQUE(order_id,scope_id,number), UNIQUE(id,order_id,scope_id),
 FOREIGN KEY(order_id,scope_id) REFERENCES order_scope_revisions(order_id,id)
);
CREATE TABLE IF NOT EXISTS order_supplement_fields(
 id uuid PRIMARY KEY, round_id uuid NOT NULL, order_id varchar(255) NOT NULL, scope_id uuid NOT NULL,
 target text NOT NULL, label text NOT NULL, original text NOT NULL, question text NOT NULL,
 priority text NOT NULL CHECK(priority IN ('REQUIRED','OPTIONAL','CONDITIONAL')),
 response_type text NOT NULL CHECK(response_type IN ('CORRECTION','EXPLANATION','DOCUMENT')),
 stage_gate text NOT NULL CHECK(stage_gate IN ('REVIEW','QUOTE','NONE')),
 state text NOT NULL DEFAULT 'OPEN' CHECK(state IN ('OPEN','SENT','ACCEPTED','WITHDRAWN','REVISION')),
 version bigint NOT NULL DEFAULT 0, draft text, reply text, response_kind text, review text,
 previous_id uuid REFERENCES order_supplement_fields(id), answered_at timestamptz,
 FOREIGN KEY(round_id,order_id,scope_id) REFERENCES order_supplement_rounds(id,order_id,scope_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS supplement_active_field ON order_supplement_fields(order_id,scope_id,target)
 WHERE state IN ('OPEN','SENT');
CREATE INDEX IF NOT EXISTS supplement_by_round ON order_supplement_fields(round_id);
CREATE UNIQUE INDEX IF NOT EXISTS supplement_single_successor ON order_supplement_fields(previous_id) WHERE previous_id IS NOT NULL;
CREATE TABLE IF NOT EXISTS order_supplement_merges(
 draft_id uuid NOT NULL REFERENCES order_manager_proposal_drafts(id), version bigint NOT NULL,
 field_id uuid NOT NULL REFERENCES order_supplement_fields(id),
 actor_id varchar(255) NOT NULL REFERENCES users(id), decision text NOT NULL CHECK(decision IN ('CUSTOMER','MANAGER','CUSTOM')),
 reason text NOT NULL, manager_value text NOT NULL, merged_value text NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(draft_id,version,field_id)
);
CREATE TABLE IF NOT EXISTS order_supplement_actions(
 field_id uuid NOT NULL REFERENCES order_supplement_fields(id), version bigint NOT NULL,
 actor_id varchar(255) NOT NULL REFERENCES users(id), action text NOT NULL,note text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),PRIMARY KEY(field_id,version)
);
CREATE OR REPLACE TRIGGER immutable_supplement_actions BEFORE UPDATE OR DELETE ON order_supplement_actions
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE FUNCTION odms_supplement_gate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF EXISTS(SELECT FROM order_supplement_fields f JOIN order_scope_heads h ON h.current_id=f.scope_id
   WHERE f.order_id=NEW.order_id AND f.stage_gate<>'NONE' AND f.state IN ('OPEN','SENT','REVISION')
   AND NOT EXISTS(SELECT FROM order_supplement_fields n WHERE n.previous_id=f.id))
 THEN RAISE EXCEPTION 'Pending customer response' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER check_supplement_gate BEFORE UPDATE OF stage ON order_workflows
 FOR EACH ROW WHEN (NEW.stage='READY_FOR_QUOTATION') EXECUTE FUNCTION odms_supplement_gate();
