CREATE TABLE IF NOT EXISTS osm_geometry_cache (
 cell_key varchar(128) PRIMARY KEY,
 payload bytea NOT NULL,
 fetched_at timestamptz NOT NULL,
 fresh_until timestamptz NOT NULL,
 expires_at timestamptz NOT NULL,
 last_access timestamptz NOT NULL DEFAULT now(),
 complete boolean NOT NULL,
 object_count integer NOT NULL,
 bytes integer GENERATED ALWAYS AS (octet_length(payload)) STORED
);
CREATE INDEX IF NOT EXISTS osm_cache_expiry ON osm_geometry_cache(expires_at);
ALTER TABLE order_draft_object_origins ADD COLUMN IF NOT EXISTS osm_key varchar(64),
 ADD COLUMN IF NOT EXISTS osm_fetched_at timestamptz,
 ADD COLUMN IF NOT EXISTS converted_at timestamptz;
CREATE INDEX IF NOT EXISTS draft_osm_source ON order_draft_object_origins(draft_id,osm_key) WHERE osm_key IS NOT NULL;
