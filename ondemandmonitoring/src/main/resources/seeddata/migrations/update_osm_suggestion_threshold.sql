-- Upgrade only the original, untouched catalog. Preserve Admin overrides.
UPDATE monitoring_object_settings
SET settings = jsonb_set(settings, '{partial}', '50'::jsonb), version = version + 1
WHERE version = 1 AND settings->>'partial' = '20' AND settings->>'almost' = '90';
