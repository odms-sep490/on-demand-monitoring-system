-- P5-02. Existing orders are not enrolled. New object orders initialize in their submit transaction.
CREATE TABLE IF NOT EXISTS order_workflows (
 order_id varchar(255) PRIMARY KEY REFERENCES orders(id),
 workflow_version bigint NOT NULL DEFAULT 0 CHECK(workflow_version>=0),
 stage varchar(40) NOT NULL DEFAULT 'SUBMITTED' CHECK(stage IN
   ('SUBMITTED','INITIAL_REVIEW','FEASIBILITY_REVIEW','SURVEY','SCOPE_PREPARATION',
    'WAITING_CUSTOMER_RESPONSE','SCOPE_CONFIRMATION','READY_FOR_QUOTATION','FINISHED')),
 manager_id varchar(255) REFERENCES users(id),
 entered_at timestamptz NOT NULL DEFAULT now(),
 due_at timestamptz,
 resume_stage varchar(40),
 request_kind varchar(20),
 request_id uuid,
 finished_by varchar(255) REFERENCES users(id),
 finished_at timestamptz,
 finish_reason varchar(500),
 CHECK(due_at IS NULL OR due_at>=entered_at),
 CHECK((stage='SUBMITTED' AND manager_id IS NULL AND workflow_version=0)
    OR (stage<>'SUBMITTED' AND workflow_version>0 AND (manager_id IS NOT NULL OR stage='FINISHED'))),
 CHECK((stage='WAITING_CUSTOMER_RESPONSE' AND num_nonnulls(resume_stage,request_kind,request_id)=3
    AND ((request_kind='INFORMATION' AND resume_stage IN ('INITIAL_REVIEW','FEASIBILITY_REVIEW','SURVEY','SCOPE_PREPARATION'))
       OR (request_kind='PROPOSAL' AND resume_stage='SCOPE_PREPARATION')))
    OR (stage<>'WAITING_CUSTOMER_RESPONSE' AND num_nonnulls(resume_stage,request_kind,request_id)=0)),
 CHECK((stage='FINISHED' AND num_nonnulls(finished_by,finished_at,finish_reason)=3
    AND btrim(finish_reason)<>'' AND due_at IS NULL AND finished_at=entered_at)
    OR (stage<>'FINISHED' AND num_nonnulls(finished_by,finished_at,finish_reason)=0))
);
-- The workflow writer also runs with the optional deadline module disabled.
ALTER TABLE order_workflows ADD COLUMN IF NOT EXISTS stage_clock_version bigint;
CREATE INDEX IF NOT EXISTS workflow_queue ON order_workflows(manager_id,stage,due_at) WHERE stage<>'FINISHED';

CREATE OR REPLACE FUNCTION odms_workflow_write() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='DELETE' THEN RAISE EXCEPTION 'Workflow cannot be removed' USING ERRCODE='23514'; END IF;
 IF TG_OP='INSERT' THEN
   IF NEW.stage<>'SUBMITTED' THEN RAISE EXCEPTION 'Expected submission' USING ERRCODE='23514'; END IF;
 ELSIF OLD.stage='FINISHED' OR NEW.order_id<>OLD.order_id OR NEW.workflow_version<>OLD.workflow_version+1
       OR NEW.entered_at<OLD.entered_at THEN
   RAISE EXCEPTION 'Invalid workflow version or terminal order' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER workflow_write BEFORE INSERT OR UPDATE OR DELETE ON order_workflows
 FOR EACH ROW EXECUTE FUNCTION odms_workflow_write();

CREATE OR REPLACE FUNCTION odms_validate_workflow() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE k varchar; model text; status text; step text; kind text;
BEGIN
 IF TG_TABLE_NAME='orders' THEN k:=NEW.id; ELSE k:=NEW.order_id; END IF;
 SELECT o.service_model,o.order_status,w.stage,w.request_kind INTO model,status,step,kind
 FROM orders o LEFT JOIN order_workflows w ON w.order_id=o.id WHERE o.id=k;
 IF NOT FOUND THEN RETURN NULL; END IF;
 IF step IS NULL THEN
   IF TG_TABLE_NAME='orders' AND TG_OP='INSERT' AND model='OBJECT_SERVICES' THEN
     RAISE EXCEPTION 'New object order requires workflow' USING ERRCODE='23514';
   END IF;
   RETURN NULL;
 END IF;
 IF model<>'OBJECT_SERVICES' THEN
   RAISE EXCEPTION 'Order status incompatible with workflow' USING ERRCODE='23514';
 END IF;
 IF TG_TABLE_NAME='orders' AND TG_OP='UPDATE' THEN
   RETURN NULL;
 END IF;
 IF NOT (CASE
    WHEN step='SUBMITTED' THEN status='PENDING'
    WHEN step='FINISHED' THEN status IN ('CANCELLED','REJECTED')
    WHEN kind='INFORMATION' THEN status='NEEDS_INFO'
    ELSE status IN ('UNDER_REVIEW','APPROVED','IN_PROGRESS','COMPLETED') END)
 THEN RAISE EXCEPTION 'Order status incompatible with workflow' USING ERRCODE='23514'; END IF;
 RETURN NULL;
END $$;
DROP TRIGGER IF EXISTS workflow_pair ON order_workflows;
CREATE CONSTRAINT TRIGGER workflow_pair AFTER INSERT OR UPDATE ON order_workflows
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_validate_workflow();
DROP TRIGGER IF EXISTS workflow_order_pair ON orders;
CREATE CONSTRAINT TRIGGER workflow_order_pair AFTER INSERT OR UPDATE OF order_status,service_model ON orders
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION odms_validate_workflow();
