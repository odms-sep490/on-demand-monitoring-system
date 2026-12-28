CREATE TABLE IF NOT EXISTS order_feasibility_reviews(
 id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, scope_id uuid NOT NULL,
 actor_id varchar(255) NOT NULL REFERENCES users(id), checked_at timestamptz NOT NULL,
 source text NOT NULL, assessment jsonb NOT NULL, evidence varchar(500) NOT NULL,
 valid_until date NOT NULL, outcome text NOT NULL CHECK(outcome IN ('BLOCKED','SURVEY')),
 UNIQUE(id,scope_id), FOREIGN KEY(order_id,scope_id) REFERENCES order_scope_revisions(order_id,id)
);
CREATE INDEX IF NOT EXISTS feasibility_by_scope ON order_feasibility_reviews(scope_id,checked_at DESC);
CREATE TABLE IF NOT EXISTS order_feasibility_targets(
 review_id uuid NOT NULL, scope_id uuid NOT NULL, object_id uuid NOT NULL,
 accessible boolean NOT NULL, feasible boolean NOT NULL, responsible varchar(120) NOT NULL,
 conditions varchar(500) NOT NULL, cost_impact varchar(200) NOT NULL,
 PRIMARY KEY(review_id,object_id),
 FOREIGN KEY(review_id,scope_id) REFERENCES order_feasibility_reviews(id,scope_id),
 FOREIGN KEY(scope_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id)
);
CREATE OR REPLACE TRIGGER immutable_feasibility BEFORE UPDATE OR DELETE ON order_feasibility_reviews
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER immutable_feasibility_target BEFORE UPDATE OR DELETE ON order_feasibility_targets
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

-- The originating assessment identifies the case. A new assessment preserves prior targets.
CREATE TABLE IF NOT EXISTS order_survey_cases(
 id uuid PRIMARY KEY, scope_id uuid NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(id,scope_id), FOREIGN KEY(id,scope_id) REFERENCES order_feasibility_reviews(id,scope_id)
);
CREATE TABLE IF NOT EXISTS order_survey_targets(
 case_id uuid NOT NULL, scope_id uuid NOT NULL, object_id uuid NOT NULL, application_id uuid NOT NULL,
 decision text NOT NULL CHECK(decision IN ('REQUIRED','RECOMMENDED')), reason varchar(500) NOT NULL,
 PRIMARY KEY(case_id,application_id),
 FOREIGN KEY(case_id,scope_id) REFERENCES order_survey_cases(id,scope_id),
 FOREIGN KEY(case_id,object_id) REFERENCES order_feasibility_targets(review_id,object_id),
 FOREIGN KEY(scope_id,object_id,application_id) REFERENCES order_object_services(revision_id,object_id,application_id)
);
CREATE OR REPLACE TRIGGER immutable_survey_target BEFORE UPDATE OR DELETE ON order_survey_targets
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
