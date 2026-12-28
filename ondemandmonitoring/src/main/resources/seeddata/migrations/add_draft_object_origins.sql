-- Immutable first geometry for restore and split provenance. No changes to submitted orders.
CREATE TABLE IF NOT EXISTS order_draft_object_origins (
 draft_id uuid NOT NULL REFERENCES order_drafts(id) ON DELETE CASCADE,
 object_id uuid NOT NULL,
 initial_type varchar(48) NOT NULL,
 original jsonb NOT NULL CHECK(original->>'type' IN ('Polygon','MultiPolygon')),
 split_from uuid,
 PRIMARY KEY(draft_id,object_id),
 FOREIGN KEY(draft_id,split_from) REFERENCES order_draft_object_origins(draft_id,object_id)
);
INSERT INTO order_draft_object_origins(draft_id,object_id,initial_type,original)
SELECT d.id,(o->>'id')::uuid,o->>'typeCode',o->'geometry'
FROM order_drafts d CROSS JOIN LATERAL jsonb_array_elements(d.body->'objects') o
WHERE d.status='ACTIVE' AND d.expires_at>now() AND o->>'geometry' IS NOT NULL
ON CONFLICT DO NOTHING;
