-- Run after publishing Phase 4 defaults. Preserve explicit Admin overrides and history.
-- Only the general survey has no inherent construction scope.
BEGIN;
LOCK TABLE service_checklist_object_rules IN SHARE ROW EXCLUSIVE MODE;
INSERT INTO service_checklist_object_rules(profile_id,code,revision,type_code,state,policy,actor_id)
SELECT r.profile_id,r.code,r.revision,t.code,'PUBLISHED',
       r.policy || '{"mode":"NOT_APPLICABLE"}'::jsonb,'migration:area-video-v1'
FROM published_service_checklist_rules r
JOIN object_service_profiles p ON p.id=r.profile_id
CROSS JOIN monitoring_object_types t
WHERE p.code='AREA_MONITORING' AND r.code='GEN08' AND r.type_code IS NULL
  AND r.policy->>'mode'='OPTIONAL'
  AND t.code IN ('SPORTS','PARKING','GREEN_SPACE','FOREST','AGRICULTURE','WATER','LAND','INFRASTRUCTURE','WHOLE_AREA','OTHER')
  AND NOT EXISTS (SELECT 1 FROM service_checklist_object_rules h
                  WHERE h.profile_id=r.profile_id AND h.code=r.code AND h.type_code=t.code);
COMMIT;
