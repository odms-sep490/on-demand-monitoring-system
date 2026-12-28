-- P5-05. Upload slots are provisioned by business handlers, never by a browser.
CREATE TABLE IF NOT EXISTS order_file_rounds (
 id uuid PRIMARY KEY,
 kind varchar(16) NOT NULL CHECK(kind IN ('DRAFT','SUPPLEMENT','SURVEY')),
 draft_id uuid REFERENCES order_drafts(id),
 order_id varchar(255) REFERENCES order_workflows(order_id),
 scope_id uuid, request_id uuid,
 sealed_at timestamptz,
 FOREIGN KEY(order_id,scope_id) REFERENCES order_scope_revisions(order_id,id),
 CHECK ((kind='DRAFT' AND draft_id IS NOT NULL AND num_nonnulls(order_id,scope_id,request_id)=0)
   OR (kind<>'DRAFT' AND draft_id IS NULL AND order_id IS NOT NULL AND scope_id IS NOT NULL
       AND (kind='SUPPLEMENT')=(request_id IS NOT NULL)))
);
CREATE INDEX IF NOT EXISTS file_round_order ON order_file_rounds(order_id,scope_id);
CREATE INDEX IF NOT EXISTS file_round_draft ON order_file_rounds(draft_id);
CREATE TABLE IF NOT EXISTS order_file_items (
 round_id uuid NOT NULL REFERENCES order_file_rounds(id),
 item_id uuid NOT NULL, required boolean NOT NULL,
 PRIMARY KEY(round_id,item_id)
);
CREATE TABLE IF NOT EXISTS order_files (
 id uuid PRIMARY KEY, round_id uuid NOT NULL REFERENCES order_file_rounds(id),
 uploader_id varchar(255) NOT NULL REFERENCES users(id),
 filename varchar(180) NOT NULL, mime varchar(100) NOT NULL,
 size_bytes integer NOT NULL CHECK(size_bytes BETWEEN 1 AND 20971520),
 sha256 char(64) NOT NULL CHECK(sha256 ~ '^[0-9a-f]{64}$'),
 state varchar(12) NOT NULL DEFAULT 'UPLOADING' CHECK(state IN ('UPLOADING','VERIFYING','READY')),
 expires_at timestamptz DEFAULT now()+interval '24 hours',
 lease_id uuid, lease_until timestamptz, bucket text, object_key text,
 UNIQUE(round_id,id), UNIQUE(round_id,uploader_id,sha256), UNIQUE(bucket,object_key),
 CHECK ((state='VERIFYING' AND num_nonnulls(lease_id,lease_until)=2) OR
        (state<>'VERIFYING' AND num_nonnulls(lease_id,lease_until)=0)),
 CHECK ((state='READY' AND num_nonnulls(bucket,object_key)=2 AND expires_at IS NULL) OR
        (state<>'READY' AND num_nonnulls(bucket,object_key)=0 AND expires_at IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS order_files_expiry ON order_files(expires_at) WHERE expires_at IS NOT NULL;
CREATE TABLE IF NOT EXISTS order_file_links (
 round_id uuid NOT NULL, item_id uuid NOT NULL, file_id uuid NOT NULL,
 PRIMARY KEY(round_id,item_id,file_id),
 FOREIGN KEY(round_id,item_id) REFERENCES order_file_items(round_id,item_id),
 FOREIGN KEY(round_id,file_id) REFERENCES order_files(round_id,id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS order_file_ref ON order_file_links(file_id);
CREATE TABLE IF NOT EXISTS order_file_chunks (
 file_id uuid NOT NULL REFERENCES order_files(id) ON DELETE CASCADE,
 part integer NOT NULL CHECK(part BETWEEN 0 AND 39),
 content bytea NOT NULL CHECK(octet_length(content) BETWEEN 1 AND 524288),
 PRIMARY KEY(file_id,part)
);
CREATE OR REPLACE FUNCTION odms_files_ready(target uuid) RETURNS boolean LANGUAGE sql AS $$
 SELECT NOT EXISTS (
  SELECT FROM order_file_items i WHERE i.round_id=target AND (
   (i.required AND NOT EXISTS(SELECT FROM order_file_links l WHERE (l.round_id,l.item_id)=(i.round_id,i.item_id)))
   OR EXISTS(SELECT FROM order_file_links l JOIN order_files f ON f.id=l.file_id
       WHERE (l.round_id,l.item_id)=(i.round_id,i.item_id) AND f.state<>'READY')))
$$;
CREATE OR REPLACE FUNCTION odms_check_file_round() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.sealed_at IS NOT NULL OR (to_jsonb(OLD)-'sealed_at')<>(to_jsonb(NEW)-'sealed_at')
 THEN RAISE EXCEPTION 'Frozen file round' USING ERRCODE='23514'; END IF;
 IF NEW.sealed_at IS NOT NULL AND NOT odms_files_ready(NEW.id)
 THEN RAISE EXCEPTION 'Attachments not ready' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE OR REPLACE TRIGGER validate_order_file_round BEFORE UPDATE ON order_file_rounds
 FOR EACH ROW EXECUTE FUNCTION odms_check_file_round();

CREATE OR REPLACE FUNCTION odms_guard_file_link() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP='UPDATE' OR (SELECT sealed_at IS NOT NULL FROM order_file_rounds
    WHERE id=coalesce(NEW.round_id,OLD.round_id) FOR UPDATE)
 THEN RAISE EXCEPTION 'Immutable attachment' USING ERRCODE='23514'; END IF;
 RETURN coalesce(NEW,OLD);
END $$;
CREATE OR REPLACE TRIGGER guard_file_links BEFORE INSERT OR UPDATE OR DELETE ON order_file_links
 FOR EACH ROW EXECUTE FUNCTION odms_guard_file_link();
CREATE OR REPLACE TRIGGER guard_file_items BEFORE INSERT OR UPDATE OR DELETE ON order_file_items
 FOR EACH ROW EXECUTE FUNCTION odms_guard_file_link();
