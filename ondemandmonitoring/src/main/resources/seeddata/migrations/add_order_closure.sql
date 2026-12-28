CREATE TABLE IF NOT EXISTS order_stop_requests(
 order_id varchar(255) PRIMARY KEY REFERENCES order_workflows(order_id), customer_id varchar(255) NOT NULL REFERENCES users(id),
 reason text NOT NULL,requested_at timestamptz NOT NULL DEFAULT clock_timestamp(),coordinated_at timestamptz,
 coordinated_by varchar(255) REFERENCES users(id), coordination text
);
CREATE TABLE IF NOT EXISTS order_workflow_closures(
 order_id varchar(255) PRIMARY KEY REFERENCES order_workflows(order_id), scope_id uuid NOT NULL,
 actor_id varchar(255) NOT NULL REFERENCES users(id),action text NOT NULL CHECK(action IN ('REJECT','CANCEL')),
 reason text NOT NULL, internal_note text NOT NULL, closed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(order_id,scope_id) REFERENCES order_scope_revisions(order_id,id)
);
CREATE TABLE IF NOT EXISTS order_reorder_sources(
 new_draft uuid PRIMARY KEY, original_order varchar(255) NOT NULL REFERENCES order_workflow_closures(order_id),
 actor_id varchar(255) NOT NULL REFERENCES users(id), selected uuid[] NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE OR REPLACE TRIGGER immutable_workflow_closure BEFORE UPDATE OR DELETE ON order_workflow_closures
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
