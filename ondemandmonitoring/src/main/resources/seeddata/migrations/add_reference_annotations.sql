-- P4-10. Drafts use the V3 body. Submitted metadata is keyed by the frozen revision and file.
CREATE TABLE IF NOT EXISTS order_poi_reference_links (
 revision_id uuid NOT NULL, object_id uuid NOT NULL, poi_id uuid NOT NULL, file_id uuid NOT NULL,
 purpose text NOT NULL CHECK (purpose IN ('IDENTITY','ISSUE','EXPECTED','BEFORE','OTHER')),
 PRIMARY KEY(revision_id,poi_id,file_id),
 FOREIGN KEY(revision_id,object_id,poi_id) REFERENCES order_monitoring_poi_versions(revision_id,object_id,poi_id),
 FOREIGN KEY(revision_id,file_id) REFERENCES order_reference_revision_links(revision_id,file_id)
);
CREATE TABLE IF NOT EXISTS order_reference_annotations (
 revision_id uuid NOT NULL, file_id uuid NOT NULL, position smallint NOT NULL CHECK(position BETWEEN 0 AND 9),
 kind text NOT NULL CHECK(kind IN ('PIN','BOX','ARROW','NOTE')),
 x double precision NOT NULL CHECK(x BETWEEN 0 AND 1),
 y double precision NOT NULL CHECK(y BETWEEN 0 AND 1),
 x2 double precision CHECK(x2 BETWEEN 0 AND 1), y2 double precision CHECK(y2 BETWEEN 0 AND 1),
 note varchar(500),
 PRIMARY KEY(revision_id,file_id,position),
 FOREIGN KEY(revision_id,file_id) REFERENCES order_reference_revision_links(revision_id,file_id),
 CHECK(CASE WHEN kind IN ('BOX','ARROW') THEN x2 IS NOT NULL AND y2 IS NOT NULL
    AND (x<>x2 OR y<>y2) AND (kind<>'BOX' OR (x<>x2 AND y<>y2))
    ELSE x2 IS NULL AND y2 IS NULL END),
 CHECK(kind<>'NOTE' OR btrim(coalesce(note,''))<>'')
);
CREATE OR REPLACE TRIGGER poi_photos_frozen BEFORE UPDATE OR DELETE ON order_poi_reference_links
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
CREATE OR REPLACE TRIGGER annotations_frozen BEFORE UPDATE OR DELETE ON order_reference_annotations
 FOR EACH ROW EXECUTE FUNCTION odms_reject_service_history_edit();
