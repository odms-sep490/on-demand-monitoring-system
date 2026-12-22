-- P5-01. Run via psql -X -f on an existing ODMS base schema (including fresh installs).
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path = public, pg_catalog;
SET LOCAL lock_timeout = '5s';
SELECT pg_advisory_xact_lock(20148129);
DO $$
BEGIN
 IF to_regclass('public.order_checklist_trial_handoffs') IS NOT NULL OR
    EXISTS (SELECT FROM orders WHERE id LIKE 'sandbox-%')
 THEN RAISE EXCEPTION 'Trial database cannot be promoted'; END IF;
END $$;
\ir add_monitoring_area_limits.sql
\ir add_order_service_model.sql
\ir add_monitoring_object_catalog.sql
\ir add_order_drafts.sql
\ir add_draft_object_origins.sql
\ir add_osm_geometry_cache.sql
\ir add_draft_references.sql
\ir add_order_scopes.sql
\ir add_object_services.sql
\ir add_checklist_catalog_proposals.sql
\ir add_service_checklist_rules.sql
\ir add_order_drafts_v2.sql
\ir add_service_reference_links.sql
\ir add_draft_recovery.sql
\ir add_order_drafts_v3.sql
\ir add_scope_services.sql
\ir add_monitoring_pois.sql
\ir add_reference_annotations.sql
\ir add_checklist_recovery.sql
\ir add_order_review_issues.sql
\ir add_checklist_snapshots.sql
\ir project_checklist_snapshot.sql
\ir add_checklist_review.sql
\ir enforce_order_models.sql
\ir add_order_workflows.sql
\ir add_order_workflow_operations.sql
\ir add_order_workflow_events.sql
\ir add_order_file_rounds.sql
\ir add_order_preflight.sql
\ir add_order_submissions.sql
\ir add_order_intake.sql
\ir add_order_feasibility.sql
\ir add_order_survey_planning.sql
\ir add_order_survey_changes.sql
\ir add_order_survey_reports.sql
\ir add_order_manager_proposals.sql
\ir add_order_proposal_geometry.sql
\ir add_order_proposal_services.sql
\ir add_order_supplement_fields.sql
\ir add_order_scope_offers.sql
\ir add_order_closure.sql
\ir add_order_workflow_deadlines.sql
\ir add_order_work_calendar.sql
\ir add_order_stage_clocks.sql
\ir add_order_review_alerts.sql
\ir add_order_quote_gate.sql
\ir add_order_review_operations.sql
\ir add_order_offer_reuse.sql
\ir add_order_offline_confirmations.sql
\ir add_order_scope_rework.sql
\ir add_order_lifecycle.sql
COMMIT;
-- PostgreSQL requires CONCURRENTLY outside BEGIN.
\ir index_checklist_sources.sql
