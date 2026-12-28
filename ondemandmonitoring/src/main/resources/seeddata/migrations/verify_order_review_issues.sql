-- M06. No writes, including on historical revisions.
DO $$
BEGIN
 IF EXISTS (
   SELECT FROM order_review_issues i
   JOIN order_scope_revisions r ON r.id=i.revision_id
   LEFT JOIN order_object_services a ON a.revision_id=i.revision_id AND a.application_id=i.application_id
   WHERE r.fingerprint_version<>2 OR r.order_id<>i.order_id
      OR (i.application_id IS NOT NULL AND a.object_id IS DISTINCT FROM i.object_id)
      OR i.fingerprint !~ '^[0-9a-f]{64}$' OR i.severity='INFO'
 ) THEN RAISE EXCEPTION 'Invalid issue target or basis'; END IF;
 IF EXISTS (
   SELECT FROM order_object_services a CROSS JOIN LATERAL (
     VALUES ('CUSTOM',a.custom_request_id IS NOT NULL),
            ('CHECKLIST_ADVICE',a.application->>'checklistAdvice'='true'),
            ('OUTPUT_ADVICE',a.application->>'outputAdvice'='true')
   ) t(kind,applies)
   WHERE t.applies AND NOT EXISTS (SELECT FROM order_review_issues i
       WHERE i.revision_id=a.revision_id AND i.target_id=a.application_id AND i.issue_type=t.kind)
 ) THEN RAISE EXCEPTION 'Missing review issue'; END IF;
 IF EXISTS (
   SELECT FROM odms_review_feed GROUP BY revision_id,target_type,target_id,issue_type,context_key
   HAVING count(*)>1
 ) THEN RAISE EXCEPTION 'Duplicate issue'; END IF;
END $$;
