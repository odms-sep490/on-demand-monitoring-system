-- psql only, disposable copy. Compare the P4-13 history subquery on the same rows and statistics.
BEGIN;
DO $$ BEGIN
 IF current_database() NOT LIKE 'odms%copy%' OR current_setting('odms.isolated_test',true) IS DISTINCT FROM 'on'
 THEN RAISE EXCEPTION 'Requires an isolated copy'; END IF;
END $$;
CREATE TEMP TABLE trial_sources (LIKE order_checklist_item_sources INCLUDING INDEXES) ON COMMIT DROP;
-- A migrated copy also clones the candidate index. Remove only its temporary clone.
SELECT format('DROP INDEX pg_temp.%I', c.relname)
FROM pg_index x JOIN pg_class c ON c.oid=x.indexrelid
WHERE x.indrelid='pg_temp.trial_sources'::regclass AND c.relnamespace=pg_my_temp_schema()
  AND pg_get_indexdef(x.indexrelid) LIKE '% (scope_id, item_key, application_id) WHERE (item_key IS NOT NULL)'
\gexec
INSERT INTO trial_sources(scope_id,object_id,application_id,code,item_key,source,policy,original)
SELECT md5(s::text)::uuid,md5((n%20)::text)::uuid,md5((n%50)::text)::uuid,
       'C'||n,md5((n%150)::text)::uuid,'{"selected":true,"intent":"DEFAULT"}','{}','{}'
FROM generate_series(1,100) s CROSS JOIN generate_series(1,450) n;
ANALYZE trial_sources;
PREPARE trial_lookup AS
 SELECT (SELECT jsonb_agg(jsonb_build_object('code',s.code,'intent',s.source->>'intent') ORDER BY s.application_id)
         FROM trial_sources s WHERE s.scope_id=md5('1')::uuid AND s.item_key=md5(i::text)::uuid)
 FROM generate_series(0,149) i;
EXPLAIN (ANALYZE,BUFFERS,TIMING OFF) EXECUTE trial_lookup;
EXPLAIN (ANALYZE,BUFFERS,TIMING OFF) EXECUTE trial_lookup;
CREATE INDEX trial_source_item ON trial_sources(scope_id,item_key,application_id) WHERE item_key IS NOT NULL;
EXPLAIN (ANALYZE,BUFFERS,TIMING OFF) EXECUTE trial_lookup;
EXPLAIN (ANALYZE,BUFFERS,TIMING OFF) EXECUTE trial_lookup;
DEALLOCATE trial_lookup;
ROLLBACK;
