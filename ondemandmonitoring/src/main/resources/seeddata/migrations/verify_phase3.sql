-- Run with psql -X -f. Intentionally not part of application startup.
\set ON_ERROR_STOP on
SET default_transaction_read_only=on;
\ir verify_current_schema.sql
\ir verify_object_services.sql
\ir verify_admin_service_config.sql
\ir verify_order_drafts_v2.sql
\ir verify_service_selections.sql
\ir verify_service_reference_links.sql
\ir verify_draft_recovery.sql
\ir verify_bulk_selections.sql
\ir verify_scope_allocation.sql
\ir verify_order_scopes.sql
\ir verify_scope_services.sql
\ir verify_order_service_model.sql
\ir verify_order_review_issues.sql

DO $$
BEGIN
 IF NOT (SELECT count(*)=9 AND count(*) FILTER(WHERE pilot)=6 FROM object_service_profiles)
 THEN RAISE EXCEPTION 'Phase 3 expects nine definitions and six pilot profiles'; END IF;
 IF EXISTS (SELECT FROM orders o LEFT JOIN services s ON o.service_id=s.id
     WHERE o.service_model='SINGLE_SERVICE' AND (s.id IS NULL OR btrim(s.name)=''))
 THEN RAISE EXCEPTION 'Legacy service label missing'; END IF;
 IF EXISTS (SELECT FROM orders o LEFT JOIN order_scope_heads h ON h.order_id=o.id
     LEFT JOIN order_scope_revisions r ON r.id=h.current_id
     WHERE (o.service_model='OBJECT_SERVICES') IS DISTINCT FROM coalesce(r.fingerprint_version=2,false))
 THEN RAISE EXCEPTION 'Order model does not match current revision'; END IF;
END $$;
SELECT count(*) AS definitions, count(*) FILTER(WHERE pilot) AS pilots,
 count(*) FILTER(WHERE pilot AND catalog_service_id IS NOT NULL) AS linked,
 count(*) FILTER(WHERE pilot AND active) AS enabled FROM object_service_profiles;
SELECT service_model,count(*) AS orders FROM orders GROUP BY service_model;
RESET default_transaction_read_only;
