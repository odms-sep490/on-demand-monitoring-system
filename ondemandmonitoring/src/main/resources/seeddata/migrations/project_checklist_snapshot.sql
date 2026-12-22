-- Relational projection of an already validated, frozen V3 document.
CREATE OR REPLACE FUNCTION odms_project_checklist(sid uuid) RETURNS void LANGUAGE plpgsql AS $$
DECLARE doc jsonb; oid_ varchar; rev bigint; expected int;
BEGIN
 SELECT snapshot,order_id,revision INTO STRICT doc,oid_,rev FROM order_checklist_revisions WHERE scope_revision_id=sid;
 IF jsonb_array_length(doc->'preview'->'tasks')<>jsonb_array_length(doc->'checklists') THEN
   RAISE EXCEPTION 'Missing task metadata';
 END IF;
 INSERT INTO order_monitoring_pois(poi_id,order_id,object_id)
 SELECT (p->>'id')::uuid,oid_,(p->>'objectId')::uuid FROM jsonb_array_elements(doc->'pois') p ON CONFLICT DO NOTHING;
 INSERT INTO order_monitoring_poi_versions(revision_id,order_id,object_id,poi_id,kind,description,floor_label,direction,location)
 SELECT sid,oid_,(p->>'objectId')::uuid,(p->>'id')::uuid,p->>'kind',p->>'description',p->>'floor',p->>'direction',
 CASE p->>'kind'
   WHEN 'POINT' THEN ST_GeomFromGeoJSON(jsonb_build_object('type','Point','coordinates',p->'vertices'->0))
   WHEN 'LINE' THEN ST_GeomFromGeoJSON(jsonb_build_object('type','LineString','coordinates',p->'vertices'))
   WHEN 'POLYGON' THEN ST_GeomFromGeoJSON(jsonb_build_object('type','Polygon','coordinates',
       jsonb_build_array((p->'vertices')||jsonb_build_array(p->'vertices'->0))))
 END FROM jsonb_array_elements(doc->'pois') p;
 INSERT INTO order_monitoring_poi_services(revision_id,object_id,poi_id,application_id,checklist_code,role,sharing)
 SELECT sid,(p->>'objectId')::uuid,(p->>'id')::uuid,(l->>'applicationId')::uuid,coalesce(l->>'code',''),l->>'role',l->>'sharing'
 FROM jsonb_array_elements(doc->'pois') p,jsonb_array_elements(p->'links') l;

 INSERT INTO order_checklist_items(id,order_id,checklist_revision,scope_revision_id,object_id,item_key,content,display_order,
   source_type,review_status,evidence_policy_version,minimum_evidence_count,minimum_image_count,minimum_video_count,
   required_evidence_type,created_at,version)
 SELECT gen_random_uuid()::text,oid_,rev,sid,(task->>'objectId')::uuid,(meta->>'itemKey')::uuid,
   task->>'titleVi',pos-1,'CUSTOMER_SELECTED','PENDING',3,images+videos,images,videos,
   CASE WHEN images=0 THEN 'VIDEO' WHEN videos=0 THEN 'IMAGE' ELSE 'IMAGE_AND_VIDEO' END,now(),0
 FROM jsonb_array_elements(doc->'preview'->'tasks') WITH ORDINALITY t(task,pos)
 JOIN jsonb_array_elements(doc->'checklists') WITH ORDINALITY m(meta,pos) USING(pos)
 CROSS JOIN LATERAL (SELECT (task#>>'{evidence,totals,images}')::int images,(task#>>'{evidence,totals,videos}')::int videos) counts
 WHERE EXISTS (SELECT FROM jsonb_array_elements(task->'sources') x WHERE (x->>'selected')::boolean);

 SELECT coalesce(sum(jsonb_array_length(task->'sources')),0) INTO expected FROM jsonb_array_elements(doc->'preview'->'tasks') task;
 INSERT INTO order_checklist_item_sources(scope_id,object_id,application_id,code,item_key,source,policy,original)
 SELECT sid,(task->>'objectId')::uuid,(src->>'applicationId')::uuid,task->>'code',
   CASE WHEN (src->>'selected')::boolean THEN (meta->>'itemKey')::uuid END,src,r.policy,
   jsonb_build_object('definitionRevision',task->'revision','choice',(
     SELECT c FROM jsonb_array_elements(doc->'choices') c WHERE c->>'applicationId'=src->>'applicationId' AND c->>'code'=task->>'code'))
 FROM jsonb_array_elements(doc->'preview'->'tasks') WITH ORDINALITY t(task,pos)
 JOIN jsonb_array_elements(doc->'checklists') WITH ORDINALITY m(meta,pos) USING(pos)
 CROSS JOIN LATERAL jsonb_array_elements(task->'sources') src
 JOIN service_checklist_object_rules r ON r.id=(src->>'ruleId')::bigint AND r.code=task->>'code'
   AND r.revision=(task->>'revision')::int AND r.profile_id=(src->>'serviceId')::uuid
 WHERE task->>'objectId'=meta->>'objectId' AND task->>'code'=meta->>'definitionId';
 IF expected<>(SELECT count(*) FROM order_checklist_item_sources WHERE scope_id=sid) THEN RAISE EXCEPTION 'Incomplete source projection'; END IF;
 INSERT INTO order_checklist_evidence_requirements
 SELECT sid,i.object_id,i.item_key,g->>'key',g
 FROM jsonb_array_elements(doc->'preview'->'tasks') WITH ORDINALITY t(task,pos)
 JOIN jsonb_array_elements(doc->'checklists') WITH ORDINALITY m(meta,pos) USING(pos)
 JOIN order_checklist_items i ON i.scope_revision_id=sid AND i.item_key=(meta->>'itemKey')::uuid
 CROSS JOIN LATERAL jsonb_array_elements(task->'evidence'->'groups') g;
 INSERT INTO order_checklist_poi_requirements
 SELECT sid,(m->>'objectId')::uuid,(m->>'itemKey')::uuid,(p->>'poiId')::uuid,p
 FROM jsonb_array_elements(doc->'checklists') m,jsonb_array_elements(m->'poiRequirements') p;
 INSERT INTO order_custom_checklist_requests
 SELECT sid,(r#>>'{original,requestId}')::uuid,r FROM jsonb_array_elements(doc->'checklistRequests') r;
 INSERT INTO order_custom_checklist_targets
 SELECT sid,(r#>>'{original,requestId}')::uuid,pos,(x->>'objectId')::uuid,(x->>'applicationId')::uuid,
   (x->>'pointId')::uuid,x->>'code',x
 FROM jsonb_array_elements(doc->'checklistRequests') r,jsonb_array_elements(r#>'{original,targets}') WITH ORDINALITY t(x,pos);
 INSERT INTO order_checklist_reference_links
 SELECT sid,(p->>'fileId')::uuid,pos,(x->>'objectId')::uuid,(x->>'applicationId')::uuid,x->>'code',
   (x->>'poiId')::uuid,(x->>'requestId')::uuid,x
 FROM jsonb_array_elements(doc->'checklistPhotos') p,jsonb_array_elements(p->'links') WITH ORDINALITY t(x,pos);
 INSERT INTO order_poi_reference_links
 SELECT DISTINCT scope_id,object_id,poi_id,file_id,link->>'purpose' FROM order_checklist_reference_links
 WHERE scope_id=sid AND poi_id IS NOT NULL;
 INSERT INTO order_reference_annotations(revision_id,file_id,position,kind,x,y,x2,y2,note)
 SELECT sid,(p->>'fileId')::uuid,pos-1,x->>'kind',(x->>'x')::float8,(x->>'y')::float8,
   (x->>'x2')::float8,(x->>'y2')::float8,x->>'note'
 FROM jsonb_array_elements(doc->'checklistPhotos') p,jsonb_array_elements(p->'marks') WITH ORDINALITY t(x,pos);

 INSERT INTO order_checklist_item_lineage
 WITH edges AS (
  SELECT DISTINCT previous.id parent,previous.checklist_revision old_rev,cur.id child,previous.item_key=cur.item_key same
  FROM order_checklist_items cur JOIN order_checklist_item_sources s ON s.scope_id=sid AND s.item_key=cur.item_key
  CROSS JOIN LATERAL (
    SELECT i.* FROM order_checklist_items i JOIN order_checklist_item_sources old
      ON old.scope_id=i.scope_revision_id AND old.item_key=i.item_key
    WHERE i.order_id=oid_ AND i.checklist_revision<rev AND i.object_id=cur.object_id
      AND old.application_id=s.application_id AND old.code=s.code ORDER BY i.checklist_revision DESC LIMIT 1
  ) previous WHERE cur.scope_revision_id=sid
 )
 SELECT oid_,old_rev,parent,rev,child,CASE WHEN count(*) OVER(PARTITION BY parent)>1 THEN 'SPLIT'
   WHEN count(*) OVER(PARTITION BY child)>1 THEN 'MERGED' WHEN old_rev<rev-1 THEN 'RESTORED'
   WHEN same THEN 'CONTINUED' ELSE 'REPLACED' END FROM edges;
END $$;
