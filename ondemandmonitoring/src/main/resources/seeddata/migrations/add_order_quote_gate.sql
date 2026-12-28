-- NULL intentionally invalidates old offers without a pinned review.
ALTER TABLE order_scope_offers ADD COLUMN IF NOT EXISTS review_version bigint;
CREATE TABLE IF NOT EXISTS order_quote_receipts(
 id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, scope_id uuid NOT NULL,
 workflow_version bigint NOT NULL, order_version bigint NOT NULL, actor_id varchar(255) NOT NULL REFERENCES users(id),
 fingerprint text NOT NULL, payload jsonb NOT NULL, issued_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(order_id,workflow_version), FOREIGN KEY(order_id,scope_id) REFERENCES order_scope_revisions(order_id,id)
);
CREATE OR REPLACE TRIGGER freeze_quote_receipt BEFORE UPDATE OR DELETE ON order_quote_receipts
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE VIEW odms_quote_inputs AS
SELECT o.id order_id, s.id scope_id, o.checklist_revision, s.body, c.snapshot,
 ST_Area(s.area::geography) square_meters,
 nullif(trim(o.site_contact_name),'') IS NOT NULL AND nullif(trim(o.site_contact_phone),'') IS NOT NULL contact,
 o.preferred_date_from,o.preferred_date_to,o.start_time,o.end_time,
 o.preferred_date_to>=clock.today AND o.preferred_date_from<=o.preferred_date_to AND o.start_time<o.end_time scheduled,
 ST_IsValid(s.area) AND NOT ST_IsEmpty(s.area) AND ST_Equals(s.area,o.target_area) area_ok,
 EXISTS(SELECT FROM order_monitoring_object_versions v WHERE v.revision_id=s.id)
 AND NOT EXISTS(SELECT FROM order_monitoring_object_versions v WHERE v.revision_id=s.id AND
   (NOT ST_IsValid(v.boundary) OR NOT ST_Covers(s.area,v.boundary) OR NOT EXISTS(
    SELECT FROM order_object_services a WHERE a.revision_id=s.id AND a.object_id=v.object_id))) objects_ok,
 NOT EXISTS(SELECT FROM odms_review_feed WHERE revision_id=s.id AND status='OPEN' AND issue_type<>'CHECKLIST_ADVICE')
 AND EXISTS(SELECT FROM order_object_services a WHERE a.revision_id=s.id) services_ok,
 (c.snapshot->>'catalogVersion')::bigint=(select version from monitoring_object_settings where singleton)
 AND (c.snapshot->>'serviceConfigVersion')::bigint=(select version from order_service_settings where singleton)
 AND (c.snapshot->>'checklistConfigVersion')::bigint=(select coalesce(max(id),0)+1
   from service_checklist_object_rules where state<>'DRAFT') versions_ok,
 sub.snapshot#>>'{review,confirmation_hash}' IS NOT NULL AND sub.actor_id=o.user_id
   AND sub.checklist_revision=c.revision integrity_ok,
 f.id assessment_id, f.valid_until, f.assessment,
 (SELECT jsonb_agg(to_jsonb(ft) ORDER BY ft.object_id) FROM order_feasibility_targets ft WHERE ft.review_id=f.id) conditions,
 (SELECT jsonb_agg(to_jsonb(t) ORDER BY t.application_id) FROM order_survey_targets t WHERE t.case_id=f.id) coverage,
 (SELECT r.id FROM order_survey_report_revisions r WHERE r.case_id=f.id AND r.revoked_at IS NULL
   ORDER BY r.revision DESC LIMIT 1) report_id,
 f.outcome='SURVEY' AND NOT EXISTS(
   SELECT FROM order_monitoring_object_versions v WHERE v.revision_id=s.id AND NOT EXISTS(
    SELECT FROM order_feasibility_targets t WHERE t.review_id=f.id AND t.object_id=v.object_id AND t.accessible AND t.feasible)) feasible,
 f.valid_until>=clock.today AND nullif(trim(f.evidence),'') IS NOT NULL AND f.source LIKE 'ADMIN + %'
 AND coalesce(jsonb_array_length(f.assessment->'errors'),0)=0
 AND NOT jsonb_path_exists(f.assessment,'$.** ? (@ == "UNVERIFIED")') authorized,
 NOT EXISTS(SELECT FROM order_object_services a WHERE a.revision_id=s.id AND NOT EXISTS(
   SELECT FROM order_survey_targets t WHERE t.case_id=f.id AND t.application_id=a.application_id AND t.object_id=a.object_id
   AND CASE WHEN t.decision IN ('REQUIRED','RECOMMENDED') THEN odms_report_ready(t.case_id)
   ELSE t.effective_until>=clock.today AND EXISTS(SELECT FROM order_survey_report_revisions r
     WHERE r.id=t.report_id AND r.valid_until>=clock.today AND r.revoked_at IS NULL) END)) surveyed,
 NOT EXISTS(SELECT FROM order_supplement_fields x WHERE x.scope_id=s.id AND x.state IN ('OPEN','SENT','REVISION')
   AND (x.stage_gate<>'NONE' OR x.state='SENT') AND NOT EXISTS(SELECT FROM order_supplement_fields n WHERE n.previous_id=x.id)) supplements_ok,
 NOT EXISTS(SELECT FROM order_stop_requests WHERE order_id=o.id) AND NOT EXISTS(
   SELECT FROM order_scope_offer_states WHERE order_id=o.id AND state='OPEN') actions_ok,
 p.id offer_id,p.proposed,p.review_version,p.fingerprint,
 st.state='CONFIRMED' AND k.customer_id=o.user_id AND k.fingerprint=p.fingerprint AND p.scope_id=s.id
 AND p.checklist_revision=c.revision AND d.version=p.draft_version AND d.superseded_at IS NULL
 AND NOT EXISTS(SELECT FROM order_workflow_events e WHERE e.order_id=o.id AND e.event_type='REASSESS'
   AND e.occurred_at>=k.confirmed_at) consent
FROM orders o JOIN order_scope_heads h ON h.order_id=o.id JOIN order_scope_revisions s ON s.id=h.current_id AND s.order_id=o.id
CROSS JOIN (SELECT (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date today) clock
LEFT JOIN order_checklist_revisions c ON c.scope_revision_id=s.id AND c.order_id=o.id AND c.revision=o.checklist_revision
LEFT JOIN order_submission_receipts sub ON sub.scope_id=s.id AND sub.order_id=o.id
LEFT JOIN LATERAL (SELECT * FROM order_feasibility_reviews WHERE scope_id=s.id ORDER BY checked_at DESC,id LIMIT 1) f ON true
LEFT JOIN LATERAL (SELECT * FROM order_scope_offers WHERE order_id=o.id ORDER BY version DESC LIMIT 1) p ON true
LEFT JOIN order_scope_offer_states st ON st.offer_id=p.id AND st.order_id=o.id
LEFT JOIN order_scope_confirmations k ON k.offer_id=p.id
LEFT JOIN order_manager_proposal_drafts d ON d.id=p.draft_id AND d.scope_id=s.id;

CREATE OR REPLACE VIEW odms_quote_item_inputs AS
SELECT i.scope_revision_id scope_id,'ITEM:'||i.item_key target_key,
 jsonb_build_object(
  'sources',(SELECT jsonb_agg(jsonb_build_object('code',s.code,'serviceId',s.source->'serviceId',
    'applicationId',s.application_id,'ruleId',s.source->'ruleId','revision',v.revision,
    'required',s.source->>'outcome'='REQUIRED','criteria',v.acceptance_vi) ORDER BY s.application_id,s.code)
    FROM order_checklist_item_sources s LEFT JOIN checklist_definition_versions v ON v.code=s.code
     AND v.revision=(s.original->>'definitionRevision')::int
    WHERE s.scope_id=i.scope_revision_id AND s.item_key=i.item_key),
  'groups',coalesce((SELECT jsonb_agg(g.requirement ORDER BY g.group_key)
    FROM order_checklist_evidence_requirements g WHERE g.scope_id=i.scope_revision_id AND g.item_key=i.item_key),'[]'),
  'points',coalesce((SELECT jsonb_agg(p.poi_id ORDER BY p.poi_id) FROM order_checklist_poi_requirements p
    WHERE p.scope_id=i.scope_revision_id AND p.item_key=i.item_key),'[]'),
  'files',coalesce((SELECT jsonb_agg(DISTINCT l.file_id ORDER BY l.file_id)
    FROM order_checklist_reference_links l JOIN order_checklist_item_sources s USING(scope_id,application_id,code)
    WHERE s.scope_id=i.scope_revision_id AND s.item_key=i.item_key),'[]')
 ) facts
FROM order_checklist_items i WHERE i.scope_revision_id IS NOT NULL;
