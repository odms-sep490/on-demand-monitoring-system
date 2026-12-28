-- Disposable copy only. Mirrored links are technical fixtures, not a published catalog.
BEGIN;
DO $$
DECLARE p record; template services%ROWTYPE; temp services%ROWTYPE;
BEGIN
 IF current_database()<>'odms_p312_copy' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
 THEN RAISE EXCEPTION 'Requires an isolated acceptance copy'; END IF;
 SELECT * INTO STRICT template FROM services WHERE code='AREA_MONITORING';
 FOR p IN SELECT * FROM object_service_profiles WHERE pilot AND catalog_service_id IS NULL LOOP
   temp:=template;
   temp.id:=gen_random_uuid()::text;
   temp.name:='P312 '||p.code;
   temp.code:='P312_'||p.code;
   INSERT INTO services SELECT temp.*;
   INSERT INTO service_checklists(id,service_id,checklist_id,display_order,is_required,created_at,updated_at,version)
     SELECT gen_random_uuid()::text,temp.id,checklist_id,display_order,is_required,now(),now(),0
       FROM service_checklists WHERE service_id=template.id;
   INSERT INTO service_deliverables(id,service_id,deliverable_type_id,created_at,updated_at,version)
     SELECT gen_random_uuid()::text,temp.id,deliverable_type_id,now(),now(),0
       FROM service_deliverables WHERE service_id=template.id;
   UPDATE object_service_profiles SET catalog_service_id=temp.id WHERE id=p.id;
 END LOOP;
END $$;
COMMIT;
