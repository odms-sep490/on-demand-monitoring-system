-- P4-09. Geometry checks are shared by the draft validator and frozen revisions.
CREATE OR REPLACE FUNCTION odms_poi_coverage(zone geometry, boundary geometry, target geometry)
RETURNS text LANGUAGE sql IMMUTABLE STRICT AS $$
 SELECT CASE
   WHEN ST_IsEmpty(target) OR NOT ST_IsValid(target) OR NOT ST_IsSimple(target)
        OR (GeometryType(target)='LINESTRING' AND ST_Length(target)=0) THEN 'INVALID'
   WHEN NOT ST_Covers(zone,target) THEN 'OUTSIDE'
   WHEN ST_Covers(boundary,target) THEN 'INSIDE'
   WHEN ST_Covers(ST_Buffer(boundary::geography,3)::geometry,target) THEN 'NEAR'
   WHEN ST_Covers(ST_Buffer(boundary::geography,10)::geometry,target) THEN 'REVIEW'
   ELSE 'TOO_FAR'
 END
$$;

CREATE TABLE IF NOT EXISTS order_monitoring_pois (
 poi_id uuid PRIMARY KEY, order_id varchar(255) NOT NULL, object_id uuid NOT NULL,
 UNIQUE(order_id,object_id,poi_id),
 FOREIGN KEY(order_id,object_id) REFERENCES order_monitoring_objects(order_id,object_id)
);
CREATE TABLE IF NOT EXISTS order_monitoring_poi_versions (
 revision_id uuid NOT NULL, order_id varchar(255) NOT NULL, object_id uuid NOT NULL, poi_id uuid NOT NULL,
 kind text NOT NULL CHECK(kind IN ('WHOLE','POINT','LINE','POLYGON','RELATIVE')),
 description varchar(500), floor_label varchar(60), direction varchar(80),
 location public.geometry(Geometry,4326),
 PRIMARY KEY(revision_id,poi_id), UNIQUE(revision_id,object_id,poi_id),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(revision_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(order_id,object_id,poi_id) REFERENCES order_monitoring_pois(order_id,object_id,poi_id),
 CHECK ((location IS NULL) = (kind IN ('WHOLE','RELATIVE'))),
 CHECK (kind<>'RELATIVE' OR btrim(concat_ws('',floor_label,direction,description))<>''),
 CHECK (location IS NULL OR (ST_IsValid(location) AND NOT ST_IsEmpty(location) AND ST_IsSimple(location)
    AND ST_Covers(ST_MakeEnvelope(-180,-90,180,90,4326),location)
    AND ((kind='POINT' AND GeometryType(location)='POINT')
     OR (kind='LINE' AND GeometryType(location)='LINESTRING' AND ST_NPoints(location) BETWEEN 2 AND 50)
     OR (kind='POLYGON' AND GeometryType(location)='POLYGON' AND ST_NPoints(location)<=101))))
);
CREATE OR REPLACE FUNCTION odms_validate_poi() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.location IS NOT NULL AND NOT EXISTS (
   SELECT FROM order_scope_revisions r JOIN order_monitoring_object_versions v ON v.revision_id=r.id
   WHERE r.id=NEW.revision_id AND v.object_id=NEW.object_id
   AND odms_poi_coverage(r.area,v.boundary,NEW.location) IN ('INSIDE','NEAR','REVIEW')
 ) THEN RAISE EXCEPTION 'Invalid observation target' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER check_monitoring_poi BEFORE INSERT OR UPDATE ON order_monitoring_poi_versions
 FOR EACH ROW EXECUTE FUNCTION odms_validate_poi();

CREATE UNIQUE INDEX IF NOT EXISTS scope_application_object ON order_object_services(revision_id,object_id,application_id);
CREATE TABLE IF NOT EXISTS order_monitoring_poi_services (
 revision_id uuid NOT NULL, object_id uuid NOT NULL, poi_id uuid NOT NULL, application_id uuid NOT NULL,
 checklist_code varchar(20) NOT NULL DEFAULT '',
 role text NOT NULL CHECK(role IN ('REFERENCE','PRIORITY','REQUIRED')),
 sharing text NOT NULL CHECK(sharing IN ('SHARED','SEPARATE','MANAGER')),
 PRIMARY KEY(revision_id,poi_id,application_id,checklist_code),
 FOREIGN KEY(revision_id,object_id,poi_id) REFERENCES order_monitoring_poi_versions(revision_id,object_id,poi_id),
 FOREIGN KEY(revision_id,object_id,application_id) REFERENCES order_object_services(revision_id,object_id,application_id)
);
-- Keep historical V2 rows intact. Prefer the versioned record when an ID was converted.
CREATE OR REPLACE VIEW order_service_observation_targets AS
 SELECT v.revision_id,v.object_id,v.poi_id,l.application_id,l.checklist_code,l.role,l.sharing,
        v.kind,v.description,v.floor_label,v.direction,v.location
 FROM order_monitoring_poi_versions v JOIN order_monitoring_poi_services l USING(revision_id,object_id,poi_id)
 UNION ALL
 SELECT p.revision_id,a.object_id,p.point_id,p.application_id,'','PRIORITY','SHARED',
        'POINT',p.description,NULL,NULL,p.location
 FROM order_object_service_focus_points p JOIN order_object_services a USING(revision_id,application_id)
 WHERE NOT EXISTS (SELECT FROM order_monitoring_poi_versions v
                  WHERE v.revision_id=p.revision_id AND v.poi_id=p.point_id);

CREATE OR REPLACE TRIGGER poi_history_frozen BEFORE UPDATE OR DELETE ON order_monitoring_poi_versions
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER poi_links_frozen BEFORE UPDATE OR DELETE ON order_monitoring_poi_services
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER poi_owner_frozen BEFORE UPDATE OR DELETE ON order_monitoring_pois
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
