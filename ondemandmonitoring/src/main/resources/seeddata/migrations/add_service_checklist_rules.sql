-- P4-03. Append-only policy history for the new catalog. No write to legacy service_checklists.
CREATE TABLE IF NOT EXISTS service_checklist_object_rules (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    profile_id uuid NOT NULL,
    code varchar(20) NOT NULL,
    revision integer NOT NULL,
    type_code varchar(48) REFERENCES monitoring_object_types(code),
    state text NOT NULL CHECK (state IN ('DRAFT','PUBLISHED','RETIRED')),
    policy jsonb NOT NULL CHECK (jsonb_typeof(policy)='object'),
    actor_id text NOT NULL CHECK (btrim(actor_id)<>''),
    changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(profile_id,code,revision)
        REFERENCES object_service_checklist_candidates(profile_id,code,revision),
    CHECK ((policy->>'mode' IN ('REQUIRED','RECOMMENDED','OPTIONAL','CONDITIONAL','NOT_APPLICABLE')) IS TRUE),
    CHECK ((jsonb_typeof(policy->'count'->'min')='number'
        AND jsonb_typeof(policy->'count'->'standard')='number'
        AND jsonb_typeof(policy->'count'->'max')='number') IS TRUE),
    CHECK ((policy->>'mode'='CONDITIONAL') =
        coalesce(jsonb_typeof(policy->'condition')='object',false)),
    CHECK (policy->>'seconds' IS NULL OR (
        (policy->'seconds'->>'min')::integer BETWEEN 1 AND (policy->'seconds'->>'standard')::integer
        AND (policy->'seconds'->>'standard')::integer BETWEEN 1 AND (policy->'seconds'->>'max')::integer
        AND (policy->'seconds'->>'max')::integer <= 300) IS TRUE),
    CHECK ((policy->'count'->>'min')::integer BETWEEN 1 AND (policy->'count'->>'standard')::integer
        AND (policy->'count'->>'standard')::integer BETWEEN 1 AND (policy->'count'->>'max')::integer
        AND (policy->'count'->>'max')::integer <= 50)
);
CREATE INDEX IF NOT EXISTS ix_checklist_policy_history
    ON service_checklist_object_rules(profile_id,code,type_code,id DESC);

-- Draft edits do not replace a published policy. Retirement removes only its own scope.
CREATE OR REPLACE VIEW published_service_checklist_rules AS
SELECT * FROM (
    SELECT DISTINCT ON (profile_id,code,type_code) *
    FROM service_checklist_object_rules WHERE state <> 'DRAFT'
    ORDER BY profile_id,code,type_code,id DESC
) latest WHERE state='PUBLISHED';

-- Trace a rule back to existing service_checklists without rewriting their prices or required flags.
CREATE OR REPLACE VIEW service_checklist_rule_sources AS
SELECT r.id AS rule_id,o.seed_code,sc.service_id,sc.checklist_id
FROM service_checklist_object_rules r
JOIN object_service_profiles p ON p.id=r.profile_id
JOIN checklist_definition_origins o ON o.code=r.code AND o.revision=r.revision
LEFT JOIN checklist_definitions d ON d.seed_code=o.seed_code
LEFT JOIN service_checklists sc ON sc.service_id=p.catalog_service_id AND sc.checklist_id=d.id;
