-- Exercise real legacy constraints, triggers and the P3 sandbox gate. No committed fixtures.
BEGIN;
DO $$
DECLARE
  ord varchar:='snapshot-'||gen_random_uuid(); actor varchar; sid uuid:=gen_random_uuid();
  obj uuid:=gen_random_uuid(); app uuid:=gen_random_uuid(); key_ uuid:=gen_random_uuid(); poi uuid:=gen_random_uuid();
  draft uuid:=gen_random_uuid(); photo uuid:=gen_random_uuid();
  profile uuid; rule bigint; service jsonb; task jsonb; doc jsonb; src jsonb; meta jsonb;
  profile2 uuid; rule2 bigint; app2 uuid:=gen_random_uuid(); service2 jsonb; src2 jsonb; optional_rule bigint;
  area_ geometry:=ST_GeomFromText('POLYGON((106 10,106.001 10,106.001 10.001,106 10.001,106 10))',4326);
BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
 THEN RAISE EXCEPTION 'Disposable database only'; END IF;
 SELECT id INTO STRICT actor FROM users LIMIT 1;
 SELECT profile_id INTO STRICT profile FROM object_service_checklist_candidates WHERE code='GEN02' AND revision=1 LIMIT 1;
 INSERT INTO service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
 VALUES(profile,'GEN02',1,'PUBLISHED','{"mode":"OPTIONAL","count":{"min":1,"standard":2,"max":4}}',actor)
 RETURNING id INTO optional_rule;
 INSERT INTO service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
 VALUES(profile,'GEN01',1,'PUBLISHED','{"mode":"RECOMMENDED","count":{"min":1,"standard":2,"max":4}}',actor)
 RETURNING id INTO rule;
 service:=jsonb_build_object('applicationId',app,'objectId',obj,'sourceType','CATALOG','serviceId',profile);
 SELECT profile_id INTO STRICT profile2 FROM object_service_checklist_candidates
 WHERE code='GEN01' AND revision=1 AND profile_id<>profile LIMIT 1;
 INSERT INTO service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
 VALUES(profile2,'GEN01',1,'PUBLISHED','{"mode":"RECOMMENDED","count":{"min":1,"standard":2,"max":4}}',actor)
 RETURNING id INTO rule2;
 service2:=jsonb_build_object('applicationId',app2,'objectId',obj,'sourceType','CATALOG','serviceId',profile2);
 INSERT INTO orders(id,user_id,service_model,checklist_model,order_status,version,created_at,checklist_revision,
   start_time,end_time,data_retention_days,address,target_area,point)
 VALUES(ord,actor,'OBJECT_SERVICES','OBJECT_BASED','PENDING',0,now(),0,'07:00','11:00',30,'Test',area_,ST_PointOnSurface(area_));
 IF EXISTS (SELECT FROM pg_constraint WHERE conrelid='orders'::regclass AND conname='odms_live_order') THEN
   BEGIN
     SET CONSTRAINTS odms_model_integrity IMMEDIATE;
     RAISE EXCEPTION 'Missing head accepted';
   EXCEPTION WHEN check_violation THEN NULL; END;
   BEGIN
     INSERT INTO orders(id,user_id,order_status,version,created_at,checklist_revision,
       start_time,end_time,data_retention_days,address,target_area,point)
     VALUES('legacy-'||ord,actor,'PENDING',0,now(),0,'07:00','11:00',30,'Test',area_,ST_PointOnSurface(area_));
     RAISE EXCEPTION 'Legacy order without service accepted';
   EXCEPTION WHEN check_violation THEN NULL; END;
   BEGIN
     UPDATE orders SET id='sandbox-'||ord WHERE id=ord;
     RAISE EXCEPTION 'Trial order accepted';
   EXCEPTION WHEN check_violation THEN NULL; END;
 END IF;
 INSERT INTO order_scope_revisions(id,order_id,revision,actor_id,reason,fingerprint,area,point,body,catalog,assessment,
   report,changes,fingerprint_version,service_snapshot)
 VALUES(sid,ord,1,actor,'TEST',repeat('a',64),area_,ST_PointOnSurface(area_),
   jsonb_build_object('schemaVersion',2,'step','SERVICES_READY','catalogVersion',1,'serviceConfigVersion',1,
    'area',jsonb_build_object('address','Test','coverageAreaShape','POLYGON','radiusM',0,'coverageArea',ST_AsGeoJSON(area_)::jsonb),
    'objects',jsonb_build_array(jsonb_build_object('id',obj,'typeCode','OTHER','name','Test','description','',
        'answers','{}'::jsonb,'shape','POLYGON','geometry',ST_AsGeoJSON(area_)::jsonb)),
    'pairReasons','[]'::jsonb,'customServiceRequests','[]'::jsonb,
    'serviceApplications',jsonb_build_array(service||'{"checklistAdvice":false,"outputAdvice":false,"outputIds":[],"focusPoints":[],"referenceIds":[]}'::jsonb,
      service2||'{"checklistAdvice":false,"outputAdvice":false,"outputIds":[],"focusPoints":[],"referenceIds":[]}'::jsonb)),'{}','{}','{}','{}',2,
    jsonb_build_object('applications',jsonb_build_object(app::text,service,app2::text,service2)));
 INSERT INTO order_monitoring_objects VALUES(obj,ord);
 INSERT INTO order_monitoring_object_versions(order_id,revision_id,object_id,sort_index,item,boundary,area_m2,perimeter_m)
 VALUES(ord,sid,obj,0,'{"name":"Test"}',area_,100,40);
 INSERT INTO order_service_application_ids VALUES(app,ord,'CATALOG:'||profile);
 INSERT INTO order_object_services(order_id,revision_id,application_id,object_id,source_type,service_id,application)
 VALUES(ord,sid,app,obj,'CATALOG',profile,service);
 INSERT INTO order_service_application_ids VALUES(app2,ord,'CATALOG:'||profile2);
 INSERT INTO order_object_services(order_id,revision_id,application_id,object_id,source_type,service_id,application)
 VALUES(ord,sid,app2,obj,'CATALOG',profile2,service2);
 src:=jsonb_build_object('ruleId',rule,'applicationId',app,'serviceId',profile,'selected',true,'intent','DEFAULT');
 src2:=jsonb_build_object('ruleId',rule2,'applicationId',app2,'serviceId',profile2,'selected',true,'intent','DEFAULT');
 task:=jsonb_build_object('titleVi','Test','objectId',obj,'revision',1,'code','GEN01','sources',jsonb_build_array(src,src2),
   'evidence','{"totals":{"images":2,"videos":0},"groups":[{"key":"MAIN"}]}'::jsonb);
 meta:=jsonb_build_object('itemKey',key_,'objectId',obj,'definitionId','GEN01','poiRequirements',
    jsonb_build_array(jsonb_build_object('poiId',poi,'role','PRIORITY')));
 doc:=jsonb_build_object('schemaVersion',3,'step','CHECKLISTS_READY','preview',jsonb_build_object('tasks',jsonb_build_array(task)),
   'checklists',jsonb_build_array(meta),'pois',jsonb_build_array(jsonb_build_object('id',poi,'objectId',obj,'kind','POINT',
   'vertices','[[106.0005,10.0005]]'::jsonb,'links',jsonb_build_array(jsonb_build_object('applicationId',app,'role','PRIORITY','sharing','SHARED')))),
   'checklistRequests',jsonb_build_array(jsonb_build_object('original',jsonb_build_object('requestId',gen_random_uuid(),
   'targets',jsonb_build_array(jsonb_build_object('objectId',obj,'applicationId',app,'pointId',poi))))));
 doc:=jsonb_insert(doc,'{preview,tasks,1}',jsonb_build_object('objectId',obj,'code','GEN02','revision',1,
   'sources',jsonb_build_array(src||jsonb_build_object('ruleId',optional_rule,'selected',false))));
 doc:=jsonb_insert(doc,'{checklists,1}',jsonb_build_object('objectId',obj,'definitionId','GEN02','itemKey',gen_random_uuid()));
 INSERT INTO order_drafts(id,user_id,version,body) VALUES(draft,actor,1,'{"objects":[],"step":"OBJECTS"}');
 INSERT INTO order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,sha256,size_bytes,width,height,status)
 VALUES(photo,draft,obj,gen_random_uuid(),'test-only','snapshot-test',repeat('a',64),100,10,10,'LINKED');
 INSERT INTO order_scope_files(file_id,order_id) VALUES(photo,ord);
 INSERT INTO order_reference_revision_links(revision_id,file_id) VALUES(sid,photo);
 doc:=doc||jsonb_build_object('checklistPhotos',jsonb_build_array(jsonb_build_object('fileId',photo,
    'links',jsonb_build_array(jsonb_build_object('objectId',obj,'applicationId',app,'code','GEN01','poiId',poi,'purpose','ISSUE')),
    'marks','[{"kind":"PIN","x":0.5,"y":0.7}]'::jsonb)));
 IF current_setting('odms.quote_fixture',true)='on' THEN
   DECLARE candidate uuid; temp services%ROWTYPE;
   BEGIN
     FOREACH candidate IN ARRAY ARRAY[profile,profile2] LOOP
       SELECT * INTO STRICT temp FROM services WHERE code='AREA_MONITORING';
       temp.id:=gen_random_uuid()::text;
       temp.name:='P5 '||candidate;
       temp.code:='P5_'||substr(temp.id,1,8);
       temp.is_active:=true;
       INSERT INTO services SELECT temp.*;
       UPDATE object_service_profiles SET catalog_service_id=temp.id,active=true WHERE id=candidate;
     END LOOP;
   END;
   doc:=jsonb_set(doc-'checklistRequests','{preview,tasks,0,evidence,groups}',
     '[{"key":"MAIN","selected":"IMAGE","totals":{"images":2,"videos":0,"seconds":0}}]'::jsonb)
     ||jsonb_build_object('catalogVersion',(SELECT version FROM monitoring_object_settings WHERE singleton),
       'serviceConfigVersion',(SELECT version FROM order_service_settings WHERE singleton),
       'checklistConfigVersion',(SELECT coalesce(max(id),0)+1 FROM service_checklist_object_rules WHERE state<>'DRAFT'));
 END IF;
 INSERT INTO order_checklist_revisions(id,order_id,revision,actor_id,change_summary,created_at,version,scope_revision_id,
   snapshot,draft_id,draft_version,operation_id)
 VALUES(gen_random_uuid(),ord,1,actor,'TEST',now(),0,sid,doc,draft,1,gen_random_uuid());
 PERFORM odms_project_checklist(sid);
 INSERT INTO order_scope_heads VALUES(ord,sid);
 UPDATE orders SET checklist_revision=1 WHERE id=ord;
 IF to_regclass('order_workflows') IS NOT NULL THEN
   BEGIN
     SET CONSTRAINTS workflow_order_pair IMMEDIATE;
     RAISE EXCEPTION 'Missing workflow was accepted';
   EXCEPTION WHEN check_violation THEN NULL; END;
   IF current_setting('odms.workflow_java_test',true) IS DISTINCT FROM 'on' THEN
     INSERT INTO order_workflows(order_id) VALUES(ord);
     BEGIN
       INSERT INTO order_workflows(order_id) VALUES(ord);
       RAISE EXCEPTION 'Duplicate workflow was accepted';
     EXCEPTION WHEN unique_violation THEN NULL; END;
     BEGIN
       UPDATE order_workflows SET stage='SURVEY',manager_id=actor,workflow_version=1 WHERE order_id=ord;
       SET CONSTRAINTS workflow_pair IMMEDIATE;
       RAISE EXCEPTION 'PENDING with SURVEY was accepted';
     EXCEPTION WHEN check_violation THEN NULL; END;
     BEGIN
       UPDATE order_workflows SET workflow_version=1,stage='WAITING_CUSTOMER_RESPONSE',manager_id=actor
       WHERE order_id=ord;
       RAISE EXCEPTION 'Waiting without a request was accepted';
     EXCEPTION WHEN check_violation THEN NULL; END;
   END IF;
 END IF;
 IF (SELECT count(*) FROM order_checklist_item_sources WHERE scope_id=sid AND item_key=key_)<>2
 THEN RAISE EXCEPTION 'Merged task lost service source'; END IF;
 IF NOT EXISTS (SELECT FROM order_checklist_item_sources WHERE scope_id=sid AND code='GEN02' AND item_key IS NULL)
 OR (SELECT count(*) FROM order_checklist_items WHERE scope_revision_id=sid)<>1
 THEN RAISE EXCEPTION 'Optional task became work or lost source'; END IF;
 BEGIN
   UPDATE orders SET checklist_revision=2 WHERE id=ord;
   SET CONSTRAINTS ALL IMMEDIATE;
   RAISE EXCEPTION 'Mismatched checklist revision accepted';
 EXCEPTION WHEN check_violation THEN NULL; END;
 IF NOT EXISTS(SELECT FROM order_checklist_items WHERE order_id=ord AND item_key=key_ AND minimum_image_count=2)
 OR NOT EXISTS(SELECT FROM order_checklist_poi_requirements WHERE scope_id=sid AND poi_id=poi)
 OR (current_setting('odms.quote_fixture',true) IS DISTINCT FROM 'on'
     AND NOT EXISTS(SELECT FROM order_custom_checklist_targets WHERE scope_id=sid AND poi_id=poi))
 OR NOT EXISTS(SELECT FROM order_reference_annotations WHERE revision_id=sid AND file_id=photo)
 OR NOT EXISTS(SELECT FROM order_checklist_reference_links WHERE scope_id=sid AND file_id=photo)
 THEN RAISE EXCEPTION 'Incomplete projection'; END IF;
 BEGIN
   INSERT INTO order_checklist_evidence_requirements VALUES(sid,gen_random_uuid(),key_,'FOREIGN','{}');
   RAISE EXCEPTION 'Cross-object evidence accepted';
 EXCEPTION WHEN foreign_key_violation THEN NULL; END;
 BEGIN
   INSERT INTO order_checklist_items(id,order_id,checklist_revision,content,display_order,source_type,
      review_status,created_at,version,required_evidence_type,evidence_policy_version,minimum_evidence_count)
   VALUES(gen_random_uuid(),ord,1,'Wrong',1,'CUSTOMER_CUSTOM','PENDING',now(),0,'IMAGE_OR_VIDEO',1,1);
   RAISE EXCEPTION 'Null item key accepted';
 EXCEPTION WHEN check_violation THEN NULL; END;
END $$;
SET CONSTRAINTS ALL IMMEDIATE;
ROLLBACK;
