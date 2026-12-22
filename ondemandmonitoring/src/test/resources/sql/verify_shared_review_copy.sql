-- M06 regression on a disposable M05b copy. One request, two objects, six follow-ups.
BEGIN;
DO $$
DECLARE
 o orders%ROWTYPE; rev uuid:=gen_random_uuid(); req uuid:=gen_random_uuid();
 ob uuid; app uuid; a jsonb; objects jsonb:='[]'; apps jsonb:='[]'; frozen jsonb:='{}';
BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
 THEN RAISE EXCEPTION 'Requires a disposable database copy'; END IF;
 SELECT * INTO STRICT o FROM orders WHERE service_model='SINGLE_SERVICE' LIMIT 1;
 o.id:=gen_random_uuid()::text;
 o.order_code:='P311-'||left(o.id,8);
 o.service_model:='OBJECT_SERVICES';
 o.service_id:=NULL;
 INSERT INTO orders SELECT o.*;
 FOR n IN 1..2 LOOP
   ob:=gen_random_uuid(); app:=gen_random_uuid();
   objects:=objects||jsonb_build_object('id',ob,'name','Site '||n);
   apps:=apps||jsonb_build_object('applicationId',app,'objectId',ob,'sourceType','CUSTOM',
     'customRequestId',req,'checklistAdvice',true,'outputAdvice',true);
   frozen:=frozen||jsonb_build_object(app::text,'{}'::jsonb);
 END LOOP;
 INSERT INTO order_scope_revisions(id,order_id,revision,actor_id,reason,fingerprint,area,point,
     body,catalog,assessment,report,changes,fingerprint_version,service_snapshot)
 VALUES (rev,o.id,1,'fixture','test',repeat('a',64),
     ST_GeomFromText('POLYGON((106 10,107 10,107 11,106 10))',4326),ST_SetSRID(ST_MakePoint(106.5,10.1),4326),
     jsonb_build_object('schemaVersion',2,'step','SERVICES_READY','objects',objects,
       'customServiceRequests',jsonb_build_array(jsonb_build_object('requestId',req,'name','Survey')),
       'serviceApplications',apps,'serviceConfigVersion',1),
     '{}','{}','{}','{}',2,jsonb_build_object('configVersion',1,'applications',frozen));
 INSERT INTO order_scope_heads VALUES(o.id,rev);
 INSERT INTO order_service_request_ids VALUES(req,o.id);
 INSERT INTO order_custom_service_requests VALUES(o.id,rev,req,jsonb_build_object('requestId',req,'name','Survey'));
 FOR n IN 0..1 LOOP
   a:=apps->n; ob:=(a->>'objectId')::uuid; app:=(a->>'applicationId')::uuid;
   INSERT INTO order_monitoring_objects VALUES(ob,o.id);
   INSERT INTO order_monitoring_object_versions(order_id,revision_id,object_id,sort_index,item,boundary,area_m2,perimeter_m)
   SELECT o.id,rev,ob,n,objects->n,area,1,1 FROM order_scope_revisions WHERE id=rev;
   INSERT INTO order_service_application_ids VALUES(app,o.id,'CUSTOM:'||req::text);
   INSERT INTO order_object_services(order_id,revision_id,application_id,object_id,source_type,custom_request_id,application)
   VALUES(o.id,rev,app,ob,'CUSTOM',req,a);
 END LOOP;
 PERFORM odms_review_scope(rev);
 PERFORM odms_review_scope(rev);
 SET CONSTRAINTS ALL IMMEDIATE;
 IF NOT (SELECT count(*)=6 AND count(distinct group_id)=1 AND count(distinct application_id)=2
     AND count(*) FILTER (WHERE severity='ACTION_REQUIRED')=4 FROM odms_review_feed WHERE revision_id=rev)
 THEN RAISE EXCEPTION 'Incorrect issue grouping'; END IF;
END $$;
ROLLBACK;
