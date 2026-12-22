-- M06. Only submitted scope snapshots participate. No draft, customer or pricing writes.
CREATE UNIQUE INDEX IF NOT EXISTS scope_review_application_object
 ON order_object_services(revision_id,application_id,object_id);
CREATE TABLE IF NOT EXISTS order_review_issues (
 order_id varchar(255) NOT NULL, revision_id uuid NOT NULL, object_id uuid NOT NULL,
 application_id uuid, target_type text NOT NULL, target_id uuid NOT NULL,
 issue_type text NOT NULL, context_key text NOT NULL DEFAULT '',
 severity text NOT NULL CHECK(severity IN ('REVIEW','ACTION_REQUIRED')),
 status text NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','RESOLVED')),
 fingerprint char(64) NOT NULL, internal_note text,
 PRIMARY KEY(revision_id,target_type,target_id,issue_type,context_key),
 FOREIGN KEY(order_id,revision_id) REFERENCES order_scope_revisions(order_id,id),
 FOREIGN KEY(revision_id,object_id) REFERENCES order_monitoring_object_versions(revision_id,object_id),
 FOREIGN KEY(revision_id,application_id,object_id)
   REFERENCES order_object_services(revision_id,application_id,object_id),
 CHECK ((target_type='OBJECT' AND application_id IS NULL AND target_id=object_id)
     OR (target_type='APPLICATION' AND application_id IS NOT NULL AND target_id=application_id))
);
CREATE INDEX IF NOT EXISTS order_review_queue ON order_review_issues(order_id,revision_id,severity,status);
CREATE INDEX IF NOT EXISTS order_review_history ON order_review_issues(order_id,target_id,issue_type,context_key);

-- Replaying an immutable revision must never reset a decision or an internal note.
CREATE OR REPLACE FUNCTION odms_review_scope(rev uuid) RETURNS void LANGUAGE sql AS $$
 INSERT INTO order_review_issues(order_id,revision_id,object_id,application_id,target_type,target_id,
   issue_type,context_key,severity,fingerprint)
 SELECT a.order_id,rev,a.object_id,a.application_id,'APPLICATION',a.application_id,
   flag.kind,flag.context,flag.level,
   encode(sha256(convert_to(jsonb_build_array(v.item,a.application,q.request,f.frozen,
     (SELECT jsonb_agg(pair.value ORDER BY pair.value::text)
        FROM jsonb_array_elements(r.body->'pairReasons') pair
        WHERE a.application_id::text IN (pair.value->>'a',pair.value->>'b')),flag.context)::text,'UTF8')),'hex')
 FROM order_object_services a JOIN order_scope_revisions r ON r.id=a.revision_id
 JOIN order_monitoring_object_versions v USING(revision_id,object_id)
 LEFT JOIN order_custom_service_requests q ON q.revision_id=a.revision_id AND q.request_id=a.custom_request_id
 CROSS JOIN LATERAL (SELECT r.service_snapshot->'applications'->a.application_id::text frozen) f
 CROSS JOIN LATERAL (
   SELECT kind,'' AS context,level FROM (VALUES
     ('CUSTOM','REVIEW',a.custom_request_id IS NOT NULL),
     ('OUTSIDE','REVIEW',f.frozen->>'compatibility'='REVIEW_REQUIRED'),
     ('SPECIAL','REVIEW',btrim(a.application->>'notes')<>''),
     ('CHECKLIST_ADVICE','ACTION_REQUIRED',a.application->>'checklistAdvice'='true'),
     ('OUTPUT_ADVICE','ACTION_REQUIRED',a.application->>'outputAdvice'='true')
   ) t(kind,level,applies) WHERE applies
   UNION ALL SELECT 'PAIR_REASON',key,'REVIEW' FROM jsonb_each(f.frozen->'exceptions')
     WHERE value->>'action'='REQUIRE_REASON' AND key<a.application_id::text
 ) flag WHERE a.revision_id=rev
 ON CONFLICT DO NOTHING;

 INSERT INTO order_review_issues(order_id,revision_id,object_id,target_type,target_id,
   issue_type,context_key,severity,fingerprint)
 SELECT v.order_id,rev,v.object_id,'OBJECT',v.object_id,'UNKNOWN_FIELD',b->>'fieldCode','REVIEW',
   encode(sha256(convert_to(jsonb_build_array(v.item,b)::text,'UTF8')),'hex')
 FROM order_monitoring_object_versions v JOIN order_scope_revisions r ON r.id=v.revision_id,
   jsonb_array_elements(r.catalog->'types') t,jsonb_array_elements(t->'fields') b
 WHERE v.revision_id=rev AND t->>'code'=v.item->>'typeCode' AND b->>'required'='true'
   AND v.item->'answers'->(b->>'fieldCode')->>'unknown'='true'
 ON CONFLICT DO NOTHING;
$$;

-- Availability is live and reversible. It does not rewrite historical conclusions.
CREATE OR REPLACE VIEW odms_review_feed AS
 SELECT i.*,coalesce(a.custom_request_id,i.target_id) group_id FROM order_review_issues i
 LEFT JOIN order_object_services a USING(revision_id,application_id)
 UNION ALL
 SELECT a.order_id,a.revision_id,a.object_id,a.application_id,'APPLICATION',a.application_id,
   'UNAVAILABLE','','ACTION_REQUIRED','OPEN',NULL::char(64),NULL::text,a.application_id
 FROM order_object_services a LEFT JOIN object_service_profiles p ON p.id=a.service_id
 LEFT JOIN services s ON s.id=p.catalog_service_id
 WHERE a.service_id IS NOT NULL AND (p.active IS NOT TRUE OR s.is_active IS NOT TRUE);

DO $$
BEGIN
 IF NOT EXISTS(SELECT FROM pg_constraint WHERE conrelid='order_scope_revisions'::regclass
              AND conname='scope_review_m06') THEN
   PERFORM odms_review_scope(id) FROM order_scope_revisions WHERE fingerprint_version=2;
   ALTER TABLE order_scope_revisions ADD CONSTRAINT scope_review_m06 CHECK (fingerprint_version<>2 OR service_snapshot IS NOT NULL);
 END IF;
END $$;
