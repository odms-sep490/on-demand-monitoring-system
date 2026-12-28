-- Run only after sandbox_order_object_services.sql on a disposable copy with a legacy order.
BEGIN;
DO $$
DECLARE
 o orders%ROWTYPE;
 rev uuid := gen_random_uuid();
 ob uuid := gen_random_uuid();
 req uuid := gen_random_uuid();
 app uuid := gen_random_uuid();
 a jsonb;
BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
 THEN RAISE EXCEPTION 'Requires a disposable database copy'; END IF;
 SELECT * INTO STRICT o FROM orders WHERE service_model='SINGLE_SERVICE' LIMIT 1;
 o.id := gen_random_uuid()::text;
 o.order_code := 'P310-'||left(o.id,8);
 BEGIN
   INSERT INTO orders SELECT o.*;
   UPDATE orders SET service_id=NULL WHERE id=o.id;
   RAISE EXCEPTION 'Missing legacy service accepted';
 EXCEPTION WHEN check_violation THEN NULL;
 END;
 o.service_model := 'OBJECT_SERVICES';
 BEGIN
   INSERT INTO orders SELECT o.*;
   RAISE EXCEPTION 'Legacy service on object order accepted';
 EXCEPTION WHEN check_violation THEN NULL;
 END;
 o.service_id := NULL;
 INSERT INTO orders SELECT o.*;
 BEGIN
   SET CONSTRAINTS ALL IMMEDIATE;
   RAISE EXCEPTION 'Missing head accepted';
 EXCEPTION WHEN check_violation THEN NULL;
 END;
 a := jsonb_build_object('applicationId',app,'objectId',ob,'sourceType','CUSTOM','customRequestId',req);
 INSERT INTO order_scope_revisions(id,order_id,revision,actor_id,reason,fingerprint,area,point,
     body,catalog,assessment,report,changes,fingerprint_version,service_snapshot)
 VALUES (rev,o.id,1,'fixture','test',repeat('a',64),
     ST_GeomFromText('POLYGON((106 10,107 10,107 11,106 10))',4326),ST_SetSRID(ST_MakePoint(106.5,10.1),4326),
     jsonb_build_object('schemaVersion',2,'step','SERVICES_READY','objects',jsonb_build_array(jsonb_build_object('id',ob)),
       'serviceApplications',jsonb_build_array(a),'serviceConfigVersion',1),
     '{}','{}','{}','{}',2,jsonb_build_object('configVersion',1,'applications',jsonb_build_object(app::text,'{}'::jsonb)));
 INSERT INTO order_monitoring_objects VALUES(ob,o.id);
 INSERT INTO order_monitoring_object_versions(order_id,revision_id,object_id,sort_index,item,boundary,area_m2,perimeter_m)
 SELECT o.id,rev,ob,0,body->'objects'->0,area,1,1 FROM order_scope_revisions WHERE id=rev;
 INSERT INTO order_scope_heads VALUES(o.id,rev);
 BEGIN
   SET CONSTRAINTS ALL IMMEDIATE;
   RAISE EXCEPTION 'Object without application accepted';
 EXCEPTION WHEN check_violation THEN NULL;
 END;
 INSERT INTO order_service_request_ids VALUES(req,o.id);
 INSERT INTO order_custom_service_requests VALUES(o.id,rev,req,jsonb_build_object('requestId',req,'name','Test'));
 INSERT INTO order_service_application_ids VALUES(app,o.id,'CUSTOM:'||req::text);
 INSERT INTO order_object_services(order_id,revision_id,application_id,object_id,source_type,custom_request_id,application)
 VALUES(o.id,rev,app,ob,'CUSTOM',req,a);
 SET CONSTRAINTS ALL IMMEDIATE;
 BEGIN
   DELETE FROM order_scope_heads WHERE order_id=o.id;
   RAISE EXCEPTION 'Detached head accepted';
 EXCEPTION WHEN check_violation THEN NULL;
 END;
END $$;
ROLLBACK;
