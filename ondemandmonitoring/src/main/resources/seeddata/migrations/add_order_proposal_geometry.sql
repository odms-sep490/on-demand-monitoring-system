-- Draft-only projections. Never insert into the submitted scope or its evidence tables.
CREATE TABLE IF NOT EXISTS order_proposal_object_versions (
 draft_id uuid NOT NULL REFERENCES order_manager_proposal_drafts(id),
 version bigint NOT NULL, group_id uuid NOT NULL, object_id uuid NOT NULL,
 source_ids uuid[] NOT NULL, kind text NOT NULL, type_code text, label text NOT NULL,
 boundary geometry(Geometry,4326) NOT NULL, reason text NOT NULL, osm_key text,
 PRIMARY KEY(draft_id,version,object_id),
 CHECK(ST_IsValid(boundary) AND NOT ST_IsEmpty(boundary)),
 CHECK(kind IN ('MANUAL','OSM','EXCLUDE','RETYPE','SPLIT','MERGE'))
);
CREATE OR REPLACE FUNCTION odms_plan_objects(base_id uuid, ops jsonb)
RETURNS TABLE(gid uuid,oid uuid,src uuid[],kind text,code text,label text,shape geometry,why text,osm text)
LANGUAGE sql STABLE AS $$
 WITH groups AS (
   SELECT (x->>'id')::uuid gid,x->>'kind' kind,x->>'code' code,x->>'name' label,
    ARRAY(SELECT jsonb_array_elements_text(x->'sources')::uuid) src,
    x->>'reason' why,x->>'osmKey' osm, (x->>'parts')::int parts,x->>'axis' axis,x->>'geometry' geo
   FROM jsonb_array_elements(ops) x
 ), originals AS (
   SELECT g.*,CASE WHEN kind IN ('MANUAL','OSM') THEN ST_SetSRID(ST_GeomFromGeoJSON(geo),4326)
    ELSE (SELECT ST_Union(v.boundary) FROM order_monitoring_object_versions v
          WHERE v.revision_id=base_id AND v.object_id=ANY(g.src)) END b
   FROM groups g
 ), pieces AS (
    SELECT o.*,n,CASE WHEN kind='SPLIT' THEN
      ST_CollectionExtract(ST_Intersection(b,ST_MakeEnvelope(
       ST_XMin(b)+(ST_XMax(b)-ST_XMin(b))*CASE WHEN axis='X' THEN (n-1)::float8/parts ELSE 0 END,
       ST_YMin(b)+(ST_YMax(b)-ST_YMin(b))*CASE WHEN axis='Y' THEN (n-1)::float8/parts ELSE 0 END,
       ST_XMin(b)+(ST_XMax(b)-ST_XMin(b))*CASE WHEN axis='X' THEN n::float8/parts ELSE 1 END,
       ST_YMin(b)+(ST_YMax(b)-ST_YMin(b))*CASE WHEN axis='Y' THEN n::float8/parts ELSE 1 END,4326)),3)
     ELSE b END piece
    FROM originals o CROSS JOIN LATERAL generate_series(1,CASE WHEN kind='SPLIT' THEN parts ELSE 1 END) n
 )
 SELECT gid,CASE WHEN kind IN ('EXCLUDE','RETYPE') THEN src[1]
    ELSE md5(base_id::text||gid::text||':'||n)::uuid END,src,kind,code,
    label||CASE WHEN kind='SPLIT' THEN ' '||n ELSE '' END,piece,why,osm FROM pieces
$$;
