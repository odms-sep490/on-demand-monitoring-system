-- P3-02, read only. Run after verify_object_services.sql.
BEGIN READ ONLY;
DO $$
BEGIN
  IF EXISTS (
    SELECT FROM order_service_settings s
    WHERE s.version <> 1 + (SELECT count(*) FROM order_service_config_history)
       OR s.version <> COALESCE((SELECT max(version) FROM order_service_config_history),1)
       OR (s.default_service_id IS NOT NULL AND NOT EXISTS (
           SELECT FROM object_service_profiles p WHERE p.id=s.default_service_id AND p.active))
  ) OR EXISTS (
    SELECT FROM order_service_config_history
    WHERE version < 2 OR btrim(actor_id) = '' OR jsonb_typeof(diff) <> 'array'
       OR jsonb_array_length(diff) = 0
  ) OR EXISTS (
    SELECT FROM order_service_config_history h CROSS JOIN LATERAL jsonb_array_elements(h.diff) entry
    WHERE NOT (entry ?& ARRAY['key','before','after']) OR entry->'before' = entry->'after'
  ) THEN RAISE EXCEPTION 'Invalid object service settings or audit trail'; END IF;
END $$;
COMMIT;
