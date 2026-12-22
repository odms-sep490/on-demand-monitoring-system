-- P5-03. Scope submission keeps its existing draft and request keys.
CREATE TABLE IF NOT EXISTS order_workflow_operations (
 order_id varchar(255) NOT NULL REFERENCES order_workflows(order_id),
 actor_id varchar(255) NOT NULL REFERENCES users(id),
 operation_id uuid NOT NULL,
 action varchar(40) NOT NULL,
 request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
 correlation_id uuid NOT NULL,
 result jsonb NOT NULL CHECK (jsonb_typeof(result)='object' AND result ?& ARRAY['stage','workflowVersion','status']),
 created_at timestamptz NOT NULL DEFAULT now(),
 expires_at timestamptz NOT NULL DEFAULT (now()+interval '7 days'),
 PRIMARY KEY(order_id,actor_id,operation_id),
 CHECK (expires_at>created_at AND expires_at<=created_at+interval '7 days')
);
CREATE INDEX IF NOT EXISTS workflow_operations_expiry ON order_workflow_operations(expires_at);
