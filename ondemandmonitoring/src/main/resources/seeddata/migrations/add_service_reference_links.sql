-- M03a. object_id on the file remains the immutable upload origin.
CREATE UNIQUE INDEX IF NOT EXISTS draft_reference_identity ON order_draft_references(draft_id,file_id);
CREATE TABLE IF NOT EXISTS order_draft_service_files (
 draft_id uuid NOT NULL,
 file_id uuid NOT NULL,
 object_id uuid NOT NULL,
 scope_type text NOT NULL CHECK(scope_type IN ('APPLICATION','REQUEST')),
 scope_id uuid NOT NULL,
 PRIMARY KEY(draft_id,object_id,scope_type,scope_id,file_id),
 FOREIGN KEY(draft_id,file_id) REFERENCES order_draft_references(draft_id,file_id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS draft_service_file_idx ON order_draft_service_files(file_id);
