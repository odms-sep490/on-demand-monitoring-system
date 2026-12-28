ALTER TABLE order_survey_appointments DROP CONSTRAINT IF EXISTS order_survey_appointments_outcome_check;
ALTER TABLE order_survey_appointments ADD CONSTRAINT order_survey_appointments_outcome_check CHECK(
 outcome IN ('EXPIRED','REPLACED','WITHDRAW','DECLINE','CANCEL','NO_SHOW','INACCESSIBLE','PARTIAL','REPORTED'));
CREATE TABLE IF NOT EXISTS order_survey_report_documents(
 id uuid PRIMARY KEY REFERENCES order_file_rounds(id),case_id uuid NOT NULL REFERENCES order_survey_cases(id),
 previous_id uuid REFERENCES order_survey_report_documents(id),actor_id varchar(255) NOT NULL REFERENCES users(id),
 version bigint NOT NULL DEFAULT 0,body jsonb NOT NULL,updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 revision_id uuid UNIQUE, published boolean NOT NULL DEFAULT false, blocks_scope boolean NOT NULL DEFAULT true,
 correction_reason varchar(500), FOREIGN KEY(revision_id,case_id) REFERENCES order_survey_report_revisions(id,case_id),
 CHECK(revision_id IS NULL OR revision_id=id),CHECK(NOT published OR revision_id IS NOT NULL)
);
CREATE UNIQUE INDEX IF NOT EXISTS survey_one_draft ON order_survey_report_documents(case_id) WHERE revision_id IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS survey_successor ON order_survey_report_documents(previous_id);
CREATE TABLE IF NOT EXISTS order_survey_findings(
 report_id uuid NOT NULL REFERENCES order_survey_report_documents(id),finding_id uuid NOT NULL,
 details jsonb NOT NULL,shared boolean NOT NULL,needs_action boolean NOT NULL,
 PRIMARY KEY(report_id,finding_id)
);
CREATE TABLE IF NOT EXISTS order_survey_finding_files(
 report_id uuid NOT NULL,finding_id uuid NOT NULL,file_id uuid NOT NULL REFERENCES order_files(id),
 PRIMARY KEY(report_id,finding_id,file_id),
 FOREIGN KEY(report_id,finding_id) REFERENCES order_survey_findings(report_id,finding_id)
);
CREATE TABLE IF NOT EXISTS order_survey_finding_resolutions(
 report_id uuid NOT NULL,finding_id uuid NOT NULL,actor_id varchar(255) NOT NULL REFERENCES users(id),
 reason varchar(500) NOT NULL CHECK(btrim(reason)<>''),resolved_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(report_id,finding_id),
 FOREIGN KEY(report_id,finding_id) REFERENCES order_survey_findings(report_id,finding_id)
);
CREATE OR REPLACE TRIGGER frozen_survey_document BEFORE UPDATE OR DELETE ON order_survey_report_documents
 FOR EACH ROW WHEN (OLD.revision_id IS NOT NULL) EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER frozen_survey_finding BEFORE UPDATE OR DELETE ON order_survey_findings
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER frozen_survey_link BEFORE UPDATE OR DELETE ON order_survey_finding_files
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER frozen_survey_resolution BEFORE UPDATE OR DELETE ON order_survey_finding_resolutions
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE FUNCTION odms_report_ready(target uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
 SELECT EXISTS(
  SELECT FROM order_survey_report_revisions r JOIN order_survey_report_documents d ON d.revision_id=r.id
  WHERE r.case_id=target AND r.revoked_at IS NULL AND r.valid_until>=(now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
  AND NOT d.blocks_scope AND NOT EXISTS(SELECT FROM order_survey_report_documents n WHERE n.previous_id=d.id)
  AND NOT EXISTS(SELECT FROM order_survey_findings f LEFT JOIN order_survey_finding_resolutions s USING(report_id,finding_id)
                 WHERE f.report_id=d.id AND f.needs_action AND s.finding_id IS NULL)
 )
$$;
CREATE OR REPLACE FUNCTION odms_check_survey_readiness() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE current_case uuid;
BEGIN
 SELECT c.id INTO current_case FROM order_scope_heads h JOIN order_survey_cases c ON c.scope_id=h.current_id
 WHERE h.order_id=NEW.order_id ORDER BY c.created_at DESC LIMIT 1;
 IF EXISTS(SELECT FROM order_survey_targets WHERE case_id=current_case AND decision IN ('REQUIRED','RECOMMENDED'))
    AND NOT odms_report_ready(current_case) THEN
  RAISE EXCEPTION 'Survey requires review' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER check_survey_readiness BEFORE UPDATE OF stage ON order_workflows
 FOR EACH ROW WHEN (NEW.stage='READY_FOR_QUOTATION') EXECUTE FUNCTION odms_check_survey_readiness();
