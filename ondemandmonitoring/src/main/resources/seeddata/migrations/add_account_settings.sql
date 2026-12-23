ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_s3_key varchar(500);
ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_updated_at timestamptz;
CREATE INDEX IF NOT EXISTS ix_users_avatar_key ON users(avatar_s3_key) WHERE avatar_s3_key IS NOT NULL;
