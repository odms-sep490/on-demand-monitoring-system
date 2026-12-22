-- Execute with psql from the directory containing the migration scripts.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
 IF current_database()<>'odms_p2_copy' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
 THEN RAISE EXCEPTION 'Expected isolated copy'; END IF;
END $$;
CREATE SCHEMA p406_verify;
SET LOCAL search_path=p406_verify,public;
\ir add_order_drafts.sql
\ir add_order_drafts_v2.sql
\ir add_draft_references.sql
\ir add_service_reference_links.sql
\ir add_draft_recovery.sql
INSERT INTO order_drafts(id,user_id,version,schema_version,body) VALUES
(gen_random_uuid(),'test',2,2,'{"schemaVersion":2,"step":"SERVICES_READY","objects":[],"area":{},"catalogVersion":1,"serviceConfigVersion":1,"serviceApplications":[],"pairReasons":[],"customServiceRequests":[]}');
INSERT INTO order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,sha256,size_bytes,width,height,status)
SELECT gen_random_uuid(),id,gen_random_uuid(),gen_random_uuid(),'test','test',repeat('a',64),1,1,1,'LINKED' FROM order_drafts;
INSERT INTO order_draft_recovery_points(draft_id,base_version,result_version,operation_type,schema_version,body,conversions,expires_at)
SELECT id,1,2,'CHANGE',2,body,'{}',now()+interval '24 hours' FROM order_drafts;
INSERT INTO order_draft_recovery_files(draft_id,file_id) SELECT draft_id,file_id FROM order_draft_references;
\ir add_order_drafts_v3.sql
\ir add_order_drafts_v3.sql
DO $$
BEGIN
 IF (SELECT count(*) FROM order_draft_recovery_points JOIN order_draft_recovery_files USING(point_id,draft_id))<>1
 THEN RAISE EXCEPTION 'Lost V2 file'; END IF;
 BEGIN
 UPDATE order_drafts SET schema_version=3;
 RAISE EXCEPTION 'Invalid shape accepted';
 EXCEPTION WHEN check_violation THEN NULL; END;
 UPDATE order_drafts SET schema_version=3,body=body||'{"schemaVersion":3,"step":"CHECKLISTS","checklists":[],"choices":[],"baseline":{},"preview":{},"checklistConfigVersion":1}'::jsonb;
 UPDATE order_drafts SET body=body||jsonb_build_object('padding',repeat('a',2097152-octet_length((body||'{"padding":""}'::jsonb)::text)));
 IF (SELECT octet_length(body::text) FROM order_drafts)<>2097152 THEN RAISE EXCEPTION 'Boundary mismatch'; END IF;
 BEGIN
 UPDATE order_drafts SET body=body||'{"extra":1}'::jsonb;
 RAISE EXCEPTION 'Accepted oversized body';
 EXCEPTION WHEN check_violation THEN NULL; END;
 INSERT INTO order_draft_recovery_points(draft_id,base_version,result_version,operation_type,schema_version,body,conversions,expires_at)
 SELECT id,2,3,'CHECKLISTS',3,body,'{}',now()+interval '24 hours' FROM order_drafts;
 INSERT INTO order_draft_recovery_files(draft_id,file_id,point_id)
 SELECT p.draft_id,f.file_id,p.point_id FROM order_draft_recovery_points p JOIN order_draft_references f USING(draft_id) WHERE p.schema_version=3;
 DELETE FROM order_draft_recovery_points WHERE schema_version=3;
 IF (SELECT count(*) FROM order_draft_recovery_files)<>1 THEN RAISE EXCEPTION 'Invalid file cascade'; END IF;
END $$;
ROLLBACK;
