CREATE TABLE IF NOT EXISTS order_intake_commands(
 order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 actor_id varchar(255) NOT NULL REFERENCES users(id), operation_id uuid NOT NULL, fingerprint char(64) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),PRIMARY KEY(order_id,actor_id,operation_id)
);
CREATE TABLE IF NOT EXISTS order_manager_assignments(
 id uuid PRIMARY KEY, order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 manager_id varchar(255) NOT NULL REFERENCES users(id), actor_id varchar(255) NOT NULL REFERENCES users(id),
 started_at timestamptz NOT NULL DEFAULT clock_timestamp(), ended_at timestamptz,
 reason varchar(500), UNIQUE(order_id,id), CHECK(ended_at IS NULL OR ended_at>=started_at)
);
CREATE UNIQUE INDEX IF NOT EXISTS one_active_order_assignment ON order_manager_assignments(order_id) WHERE ended_at IS NULL;
CREATE INDEX IF NOT EXISTS order_manager_load ON order_manager_assignments(manager_id) WHERE ended_at IS NULL;
CREATE TABLE IF NOT EXISTS order_manager_transfers(
 id uuid PRIMARY KEY,order_id varchar(255) NOT NULL, assignment_id uuid NOT NULL,
 target_id varchar(255) NOT NULL REFERENCES users(id),requested_by varchar(255) NOT NULL REFERENCES users(id),
 reason varchar(500) NOT NULL CHECK(btrim(reason)<>''),requested_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 status varchar(15) NOT NULL CHECK(status IN ('OPEN','ACCEPTED','DECLINED','WITHDRAWN','OVERRIDDEN')),
 resolved_by varchar(255) REFERENCES users(id),resolution varchar(500),resolved_at timestamptz,
 FOREIGN KEY(order_id,assignment_id) REFERENCES order_manager_assignments(order_id,id),
 CHECK((status='OPEN' AND resolved_at IS NULL AND resolved_by IS NULL) OR
       (status<>'OPEN' AND resolved_at IS NOT NULL AND resolved_by IS NOT NULL))
);
CREATE UNIQUE INDEX IF NOT EXISTS one_order_transfer ON order_manager_transfers(order_id) WHERE status='OPEN';
CREATE INDEX IF NOT EXISTS transfer_inbox ON order_manager_transfers(target_id) WHERE status='OPEN';

CREATE TABLE IF NOT EXISTS order_intake_reviews(
 id uuid PRIMARY KEY,order_id varchar(255) NOT NULL,scope_id uuid NOT NULL,
 actor_id varchar(255) NOT NULL REFERENCES users(id), created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 decision varchar(20) NOT NULL CHECK(decision IN ('CLEAR','CLARIFY','DUPLICATE')),
 related_order_id varchar(255) REFERENCES orders(id),reason varchar(500) NOT NULL,checks jsonb NOT NULL,
 FOREIGN KEY(order_id,scope_id) REFERENCES order_scope_revisions(order_id,id),
 CHECK(related_order_id IS NULL OR order_id<>related_order_id),
 CHECK(decision<>'DUPLICATE' OR related_order_id IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS intake_scope ON order_intake_reviews(order_id,scope_id,created_at DESC);
CREATE OR REPLACE TRIGGER immutable_intake_review BEFORE UPDATE OR DELETE ON order_intake_reviews
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE FUNCTION odms_close_assignment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE order_manager_transfers SET status='WITHDRAWN',resolved_at=clock_timestamp(),resolved_by=NEW.finished_by
 WHERE order_id=NEW.order_id AND status='OPEN';
 UPDATE order_manager_assignments SET ended_at=clock_timestamp() WHERE order_id=NEW.order_id AND ended_at IS NULL;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER close_order_assignment AFTER UPDATE OF stage ON order_workflows
 FOR EACH ROW WHEN (NEW.stage='FINISHED') EXECUTE FUNCTION odms_close_assignment();
