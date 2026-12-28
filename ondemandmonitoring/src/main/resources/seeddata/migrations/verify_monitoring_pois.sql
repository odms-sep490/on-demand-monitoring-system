-- Read-only. V2 snapshots must remain available exactly once unless explicitly converted.
DO $$
BEGIN
 IF EXISTS (
   SELECT 1 FROM order_object_service_focus_points f
   LEFT JOIN order_monitoring_poi_versions v ON v.revision_id=f.revision_id AND v.poi_id=f.point_id
   LEFT JOIN order_service_observation_targets t ON t.revision_id=f.revision_id
     AND t.poi_id=f.point_id AND t.application_id=f.application_id
   WHERE v.poi_id IS NULL GROUP BY f.revision_id,f.point_id
   HAVING count(t.poi_id)<>1
 ) THEN RAISE EXCEPTION 'Missing or duplicate legacy focus point'; END IF;
 IF EXISTS (
   SELECT 1 FROM order_monitoring_poi_versions v JOIN order_scope_revisions r ON r.id=v.revision_id
   JOIN order_monitoring_object_versions o USING (revision_id,object_id)
   WHERE v.location IS NOT NULL AND odms_poi_coverage(r.area,o.boundary,v.location)
     NOT IN ('INSIDE','NEAR','REVIEW')
 ) THEN RAISE EXCEPTION 'Out-of-scope POI'; END IF;
 IF EXISTS (
   SELECT 1 FROM order_monitoring_poi_services GROUP BY revision_id,application_id
   HAVING count(DISTINCT poi_id)>5
 ) THEN RAISE EXCEPTION 'More than five distinct POIs for a service'; END IF;
END $$;
