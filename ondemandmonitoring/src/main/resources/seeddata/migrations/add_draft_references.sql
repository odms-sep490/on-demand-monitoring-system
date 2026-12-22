-- Immutable storage keys. Reserve a row before I/O and publish IDs only after verification.
CREATE TABLE IF NOT EXISTS order_draft_references (
 file_id uuid PRIMARY KEY,
 draft_id uuid NOT NULL REFERENCES order_drafts(id),
 object_id uuid NOT NULL,
 request_id uuid NOT NULL,
 bucket varchar(255) NOT NULL,
 object_key varchar(1024) NOT NULL,
 sha256 char(64) NOT NULL,
 size_bytes integer NOT NULL CHECK(size_bytes > 0),
 width integer NOT NULL CHECK(width BETWEEN 1 AND 2560),
 height integer NOT NULL CHECK(height BETWEEN 1 AND 2560),
 content_type text NOT NULL DEFAULT 'image/jpeg' CHECK(content_type='image/jpeg'),
 status text NOT NULL CHECK(status IN ('PENDING','UPLOADED','LINKED','DETACHED')),
 created_at timestamptz NOT NULL DEFAULT now(),
 changed_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(draft_id,object_id,request_id),
 UNIQUE(bucket,object_key)
);
CREATE INDEX IF NOT EXISTS draft_reference_age ON order_draft_references(status,changed_at);
-- Retained scope revisions pin files independently of the active draft.
CREATE TABLE IF NOT EXISTS order_reference_revision_links (
 revision_id uuid NOT NULL,
 file_id uuid NOT NULL REFERENCES order_draft_references(file_id) ON DELETE RESTRICT,
 PRIMARY KEY(revision_id,file_id)
);
CREATE INDEX IF NOT EXISTS revision_reference_files ON order_reference_revision_links(file_id);
