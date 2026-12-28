-- P4-15. Sandbox only. No live quotation, mission, or contract references.
DO $$
BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR EXISTS (
   SELECT FROM pg_constraint WHERE conrelid='orders'::regclass AND conname='odms_live_order')
 THEN RAISE EXCEPTION 'Trial schema requires a sandbox'; END IF;
END $$;
CREATE TABLE IF NOT EXISTS order_checklist_trial_handoffs (
 id uuid PRIMARY KEY, order_id varchar NOT NULL, revision bigint NOT NULL, scope_id uuid NOT NULL,
 review_version bigint NOT NULL, actor_id varchar NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 fingerprint char(64) NOT NULL, simulation jsonb NOT NULL, payload jsonb NOT NULL,
 UNIQUE(scope_id,review_version),
 FOREIGN KEY(order_id,revision,scope_id) REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id),
 FOREIGN KEY(scope_id,review_version) REFERENCES order_checklist_review_events(scope_id,version),
 CHECK ((payload->>'schemaVersion'='1' AND payload->>'scopeId'=scope_id::text
     AND payload->>'orderId'=order_id AND (payload->>'revision')::bigint=revision
     AND (payload->>'reviewVersion')::bigint=review_version
     AND jsonb_array_length(payload->'work')>0 AND payload->>'sandbox'='true') IS TRUE)
);
CREATE OR REPLACE TRIGGER freeze_trial_handoff BEFORE UPDATE OR DELETE ON order_checklist_trial_handoffs
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE FUNCTION odms_check_trial_scope() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR NOT EXISTS (
     SELECT FROM orders o JOIN order_scope_heads h ON h.order_id=o.id
     JOIN order_checklist_revisions c ON c.scope_revision_id=h.current_id
     WHERE o.id=NEW.order_id AND o.checklist_model='OBJECT_BASED' AND o.order_status IN ('PENDING','UNDER_REVIEW')
       AND h.current_id=NEW.scope_id AND o.checklist_revision=NEW.revision AND c.draft_id IS NOT NULL
       AND NEW.review_version=(SELECT max(version) FROM order_checklist_review_events WHERE scope_id=NEW.scope_id)
     FOR UPDATE OF o)
 THEN RAISE EXCEPTION 'Trial handoff requires current sandbox scope' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER validate_trial_scope BEFORE INSERT ON order_checklist_trial_handoffs
 FOR EACH ROW EXECUTE FUNCTION odms_check_trial_scope();

CREATE OR REPLACE VIEW odms_trial_item_inputs AS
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
