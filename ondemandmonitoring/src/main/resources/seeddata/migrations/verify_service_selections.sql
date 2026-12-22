-- P3-04. Run after verify_order_drafts_v2.sql. Drafts can legitimately be incomplete.
BEGIN READ ONLY;
DO $$
BEGIN
  IF EXISTS (
    WITH drafts AS (
      SELECT id,body FROM order_drafts WHERE schema_version=2
    ), apps AS (
      SELECT d.id,a->>'objectId' obj,a->>'applicationId' app,a->>'serviceId' service
      FROM drafts d CROSS JOIN LATERAL jsonb_array_elements(d.body->'serviceApplications') a
    ), reasons AS (
      SELECT d.id,r->>'objectId' obj,r->>'a' a,r->>'b' b
      FROM drafts d CROSS JOIN LATERAL jsonb_array_elements(d.body->'pairReasons') r
    )
    SELECT FROM apps WHERE service IS NOT NULL GROUP BY id,obj,service HAVING count(*)>1
    UNION ALL
    SELECT FROM reasons r WHERE a IS NULL OR b IS NULL OR a>=b OR
      (SELECT count(*) FROM apps x WHERE x.id=r.id AND x.obj=r.obj
        AND x.service IS NOT NULL AND x.app IN (r.a,r.b))<>2
    UNION ALL
    SELECT FROM reasons GROUP BY id,a,b HAVING count(*)>1
    UNION ALL
    SELECT FROM drafts d CROSS JOIN LATERAL jsonb_array_elements(d.body->'objects') o
    WHERE d.body->>'step'='SERVICES_READY'
      AND NOT EXISTS (SELECT FROM apps x WHERE x.id=d.id AND x.obj=o->>'id')
  ) THEN RAISE EXCEPTION 'Invalid service selections in V2 draft'; END IF;
END $$;
COMMIT;
