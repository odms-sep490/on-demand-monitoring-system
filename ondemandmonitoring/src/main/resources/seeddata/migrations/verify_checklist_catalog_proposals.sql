-- P4-02 review catalog revision 1. Read-only verification, after verify_phase3.sql.
\set ON_ERROR_STOP on
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
DO $$
BEGIN
  IF NOT (SELECT count(*)=38 AND count(*) FILTER(WHERE stage='PROPOSED')=28
          FROM checklist_definition_versions WHERE revision=1) THEN
    RAISE EXCEPTION 'Incomplete review catalog';
  END IF;
  IF (SELECT count(*) FROM checklist_definition_origins WHERE revision=1) <> 21
    OR EXISTS (SELECT 'S40'||lpad(n::text,2,'0') FROM generate_series(1,21) n
      EXCEPT SELECT seed_code FROM checklist_definition_origins WHERE revision=1) THEN
    RAISE EXCEPTION 'Missing or duplicate S4001-S4021 lineage';
  END IF;
  IF (SELECT count(*) FROM object_service_checklist_candidates WHERE revision=1) <> 80
    OR (SELECT count(DISTINCT profile_id) FROM object_service_checklist_candidates WHERE revision=1) <> 9
    OR EXISTS (SELECT code FROM checklist_definition_versions WHERE revision=1
               EXCEPT SELECT code FROM object_service_checklist_candidates WHERE revision=1) THEN
    RAISE EXCEPTION 'Unassigned proposal or missing service';
  END IF;
  IF NOT EXISTS (SELECT FROM checklist_definition_versions v
     JOIN checklist_definition_origins o USING(code,revision)
     WHERE o.seed_code='S4021' AND revision=1 AND media_type='VIDEO' AND image_criterion_vi IS NULL)
     OR NOT EXISTS (SELECT FROM checklist_definition_versions v
     JOIN checklist_definition_origins o USING(code,revision)
     WHERE o.seed_code='S4020' AND revision=1 AND media_type='IMAGE'
       AND image_criterion_vi LIKE '%ít nhất một mặt ngoài%') THEN
    RAISE EXCEPTION 'Unexpected exterior image or perimeter video criteria';
  END IF;
END $$;
SELECT o.seed_code AS missing_source
FROM checklist_definition_origins o LEFT JOIN checklist_definitions d USING(seed_code)
WHERE o.revision=1 AND d.id IS NULL ORDER BY 1;

SELECT p.code, p.active, count(*) AS proposed_tasks
FROM object_service_profiles p JOIN object_service_checklist_candidates c ON c.profile_id=p.id
WHERE c.revision=1 GROUP BY p.code,p.active ORDER BY p.code;

SELECT count(*) AS cells, count(m.service_id) AS configured,
       count(*) FILTER(WHERE m.service_id IS NULL) AS review_required_by_default
FROM monitoring_object_types t CROSS JOIN object_service_profiles p
LEFT JOIN monitoring_object_type_services m ON m.service_id=p.id AND m.object_type_code=t.code;
COMMIT;
