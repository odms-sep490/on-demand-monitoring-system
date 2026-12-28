-- Normalize legacy checklist policy modes (REQUIRED / OPTIONAL) into uniform RECOMMENDED suggestions.
UPDATE service_checklist_object_rules
SET policy = jsonb_set(policy, '{mode}', '"RECOMMENDED"', true)
WHERE policy->>'mode' IN ('REQUIRED', 'OPTIONAL');
