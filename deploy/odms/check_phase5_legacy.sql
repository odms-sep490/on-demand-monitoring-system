-- psql -X -v ON_ERROR_STOP=1 -f check_phase5_legacy.sql
-- Read-only veto for releases requiring every order to have one service.
-- Passing is a necessary condition only. Still verify the actual candidate image.
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SELECT count(*) AS total_orders,
 count(*) FILTER(WHERE service_model='SINGLE_SERVICE') AS legacy_orders,
 count(*) FILTER(WHERE service_id IS NULL OR service_model IS DISTINCT FROM 'SINGLE_SERVICE') AS incompatible_orders
FROM orders;
DO $$
BEGIN
 IF EXISTS(SELECT FROM orders WHERE service_id IS NULL OR service_model IS DISTINCT FROM 'SINGLE_SERVICE')
    OR EXISTS(SELECT FROM order_workflows)
    OR EXISTS(SELECT FROM order_quote_receipts)
 THEN RAISE EXCEPTION 'Legacy rollback blocked: preserve the object-aware reader';
 END IF;
END $$;
ROLLBACK;
