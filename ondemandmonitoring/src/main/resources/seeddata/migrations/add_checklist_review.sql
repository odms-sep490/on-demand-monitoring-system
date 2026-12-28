-- P4-14. Apply after project_checklist_snapshot.sql. Never rewrite customer snapshots.
CREATE TABLE IF NOT EXISTS order_checklist_review_events(
 order_id varchar NOT NULL, revision bigint NOT NULL, scope_id uuid NOT NULL,
 version bigint NOT NULL CHECK(version>0), operation_id uuid NOT NULL, actor_id varchar NOT NULL,
 fingerprint char(64) NOT NULL, action text NOT NULL CHECK(action IN
 ('ACCEPT','DRAFT','PROPOSE','CONFIRM','REQUEST_INFO','REJECT','ADVISE','REOPEN')),
 created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(scope_id,version), UNIQUE(scope_id,operation_id),
 FOREIGN KEY(order_id,revision,scope_id) REFERENCES order_checklist_revisions(order_id,revision,scope_revision_id)
);
CREATE TABLE IF NOT EXISTS order_checklist_proposals(
 scope_id uuid NOT NULL, version bigint NOT NULL, target_key text NOT NULL,
 decision jsonb NOT NULL CHECK(jsonb_typeof(decision)='object'
   AND decision ?& array['reviewStatus','stage','guidanceVersion','members']
   AND decision->>'reviewStatus' IN ('PENDING','INCLUDED','ADDITIONAL','DUPLICATE','REJECTED')
   AND decision->>'stage' IN
   ('ACCEPTED','DRAFT','PROPOSED','CONFIRMED','NEEDS_INFO','REJECTED','ADVISED','REOPENED')),
 PRIMARY KEY(scope_id,target_key,version),
 FOREIGN KEY(scope_id,version) REFERENCES order_checklist_review_events(scope_id,version)
);
CREATE INDEX IF NOT EXISTS checklist_proposal_event ON order_checklist_proposals(scope_id,version);
CREATE OR REPLACE TRIGGER freeze_review_event BEFORE UPDATE OR DELETE ON order_checklist_review_events
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER freeze_review_proposal BEFORE UPDATE OR DELETE ON order_checklist_proposals
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();

CREATE OR REPLACE VIEW odms_checklist_review_targets AS
WITH targets AS (
 SELECT i.scope_revision_id scope_id,i.object_id,'ITEM:'||i.item_key target_key,i.content::text title,
    jsonb_build_object('images',i.minimum_image_count,'videos',i.minimum_video_count,
      'sources',jsonb_agg(s.source||jsonb_build_object('code',s.code,'choice',s.original->'choice',
          'serviceName',c.snapshot->'serviceNames'->(s.source->>'serviceId')) ORDER BY s.application_id),
      'points',(SELECT jsonb_agg(p.poi_id) FROM order_checklist_poi_requirements p
          WHERE p.scope_id=i.scope_revision_id AND p.item_key=i.item_key)) original,
    CASE WHEN bool_or(nullif(btrim(s.source->>'exceptionReason'),'') IS NOT NULL
                   OR nullif(btrim(s.source->>'splitReason'),'') IS NOT NULL)
         THEN 'EXCEPTION'
         WHEN bool_or(nullif(btrim(s.source->>'notes'),'') IS NOT NULL
                   OR s.source->>'library'='REVIEW_REQUIRED' OR s.source->>'conditional'='true'
                   OR s.source->>'outcome' LIKE '%REVIEW%'
                   OR coalesce(s.original#>>'{choice,evidence}','[]')<>'[]') THEN 'CUSTOMIZED'
         WHEN EXISTS(SELECT FROM order_checklist_poi_requirements p WHERE p.scope_id=i.scope_revision_id
                     AND p.item_key=i.item_key) THEN 'POI'
         ELSE 'STANDARD' END risk
 FROM order_checklist_items i JOIN order_checklist_item_sources s
 ON s.scope_id=i.scope_revision_id AND s.item_key=i.item_key
 JOIN order_checklist_revisions c ON c.scope_revision_id=s.scope_id
 GROUP BY i.id
 UNION ALL
 SELECT t.scope_id,t.object_id,'REQUEST:'||t.request_id||':'||t.position,
   coalesce(nullif(r.request#>>'{original,name}',''),r.request#>>'{original,description}'),
   (r.request->'original')||jsonb_build_object('target',t.target),
   CASE WHEN r.request#>>'{original,kind}'='ADVICE' THEN 'ADVICE' ELSE 'CUSTOM' END
 FROM order_custom_checklist_targets t JOIN order_custom_checklist_requests r USING(scope_id,request_id)
 UNION ALL
 SELECT a.revision_id,a.object_id,'SERVICE:'||a.application_id,
   coalesce(r.snapshot->'serviceNames'->>a.service_id::text,a.application->>'reason'),
   a.application,'ADVICE'
 FROM order_object_services a JOIN order_checklist_revisions r ON r.scope_revision_id=a.revision_id
 WHERE a.application->>'checklistAdvice'='true' OR a.custom_request_id IS NOT NULL
    OR (r.snapshot#>'{preview,advice}') @> jsonb_build_array(a.application_id)
 UNION ALL
 SELECT scope_id,object_id,'EXCEPTION:'||application_id||':'||code,code,source,'EXCEPTION'
 FROM order_checklist_item_sources
 WHERE item_key IS NULL AND nullif(btrim(source->>'exceptionReason'),'') IS NOT NULL
)
SELECT t.scope_id,t.object_id,t.target_key,t.title,t.original,v.item->>'name' object_name,
 CASE WHEN t.risk='STANDARD' AND EXISTS(SELECT FROM odms_review_feed f
       WHERE f.revision_id=t.scope_id AND (f.object_id=t.object_id OR f.object_id IS NULL)
       AND f.status='OPEN') THEN 'SERVICE_REVIEW' ELSE t.risk END risk
FROM targets t LEFT JOIN order_monitoring_object_versions v
 ON v.revision_id=t.scope_id AND v.object_id=t.object_id;
