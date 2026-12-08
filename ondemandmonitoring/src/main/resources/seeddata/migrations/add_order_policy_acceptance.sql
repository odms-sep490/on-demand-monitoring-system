-- Nullable for existing orders: never fabricate retroactive consent.
ALTER TABLE orders ADD COLUMN IF NOT EXISTS policy_version varchar(20);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS policy_content_hash varchar(64);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS policy_locale varchar(5);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS policy_accepted_by varchar(100);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS policy_accepted_at timestamp with time zone;
ALTER TABLE orders ADD COLUMN IF NOT EXISTS policy_snapshot text;
