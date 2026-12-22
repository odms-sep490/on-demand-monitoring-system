-- Read-only M01 checks. Admin may change the matrix after seeding.
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM order_service_settings s CROSS JOIN monitoring_object_settings o
      WHERE s.version > 0 AND s.per_order >= (o.settings->>'objectLimit')::int)
    OR EXISTS (SELECT FROM service_combination_rules WHERE a >= b)
    OR EXISTS (
      SELECT FROM object_service_profiles p
      LEFT JOIN services s ON s.id=p.catalog_service_id
      WHERE p.active AND (s.is_active IS NOT TRUE
        OR NOT EXISTS (SELECT FROM monitoring_object_type_services m
            JOIN monitoring_object_types t ON t.code=m.object_type_code
            WHERE m.service_id=p.id AND t.active AND m.compatibility IN ('RECOMMENDED','AVAILABLE'))
        OR NOT EXISTS (SELECT FROM service_checklists l JOIN checklist_definitions c ON c.id=l.checklist_id
            WHERE l.service_id=s.id AND c.is_active AND btrim(c.content)<>'')
        OR NOT EXISTS (SELECT FROM service_deliverables d JOIN deliverable_types t ON t.id=d.deliverable_type_id
            WHERE d.service_id=s.id AND t.is_active AND btrim(t.name)<>'')))
  THEN RAISE EXCEPTION 'Inconsistent object service configuration'; END IF;
END $$;
