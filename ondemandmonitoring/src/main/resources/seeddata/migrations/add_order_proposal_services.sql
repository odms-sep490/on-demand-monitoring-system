-- Aggregate independently by scope, object and item. Multiple sources must not multiply media.
CREATE OR REPLACE VIEW odms_proposal_work AS
 SELECT i.scope_revision_id scope_id,i.object_id,i.item_key,i.content,
   i.minimum_image_count images,i.minimum_video_count videos,
   COALESCE((SELECT sum((e.requirement#>>'{totals,seconds}')::int)
    FROM order_checklist_evidence_requirements e
    WHERE (e.scope_id,e.object_id,e.item_key)=(i.scope_revision_id,i.object_id,i.item_key)),0) seconds,
   (SELECT count(*) FROM order_checklist_poi_requirements p
    WHERE (p.scope_id,p.object_id,p.item_key)=(i.scope_revision_id,i.object_id,i.item_key)) points,
   ARRAY(SELECT DISTINCT s.application_id FROM order_checklist_item_sources s
    WHERE (s.scope_id,s.object_id,s.item_key)=(i.scope_revision_id,i.object_id,i.item_key)
    ORDER BY s.application_id) sources,
   EXISTS(SELECT FROM order_checklist_item_sources s
    WHERE (s.scope_id,s.object_id,s.item_key)=(i.scope_revision_id,i.object_id,i.item_key)
    AND s.source->>'outcome'='REQUIRED') mandatory
 FROM order_checklist_items i WHERE i.scope_revision_id IS NOT NULL;
CREATE TABLE IF NOT EXISTS order_proposal_service_changes(
 draft_id uuid NOT NULL REFERENCES order_manager_proposal_drafts(id),version bigint NOT NULL,
 scope_id uuid NOT NULL,object_id uuid NOT NULL,application_id uuid NOT NULL,
 action text NOT NULL CHECK(action IN ('REMOVE','MAP','KEEP_EXTRA')),target_id uuid,
 reason text NOT NULL CHECK(length(btrim(reason)) BETWEEN 1 AND 500),
 PRIMARY KEY(draft_id,version,application_id),
 FOREIGN KEY(scope_id,object_id,application_id) REFERENCES order_object_services(revision_id,object_id,application_id),
 CHECK((action='REMOVE')=(target_id IS NULL))
);
