-- Read-only diagnostics. Keep operational faults separate from customer SLA notices.
CREATE OR REPLACE VIEW odms_review_alerts AS
 SELECT d.order_id,o.order_code,d.manager_id,
   CASE WHEN d.pending OR d.review_at IS NOT NULL THEN
      CASE WHEN d.manager_id IS NULL THEN 'ADMIN' ELSE 'MANAGER' END ELSE d.responsible END responsible,
   d.milestone,d.due_at,d.review_at,false internal
 FROM odms_deadline_candidates d JOIN orders o ON o.id=d.order_id
 WHERE d.milestone IS NOT NULL
 UNION ALL
 SELECT d.order_id,o.order_code,NULL::varchar,'ADMIN','ESCALATED',d.due_at,NULL::timestamptz,true
 FROM odms_overdue_stages d JOIN order_stage_escalations a USING(order_id,clock_version,revision,due_at)
 JOIN orders o ON o.id=d.order_id
 UNION ALL
 SELECT w.order_id,o.order_code,w.manager_id,'ADMIN',issue.code,w.due_at,NULL::timestamptz,true
 FROM order_workflows w JOIN orders o ON o.id=w.order_id
 LEFT JOIN order_workflow_events e ON e.order_id=w.order_id AND e.sequence_no=w.workflow_version+1
 LEFT JOIN users u ON u.id=w.manager_id
 LEFT JOIN roles r ON r.role_id=u.role_id
 CROSS JOIN LATERAL (VALUES
   ('INACTIVE_MANAGER',w.manager_id IS NOT NULL AND (u.is_active IS NOT TRUE OR r.is_active IS NOT TRUE OR r.code IS DISTINCT FROM 'MANAGER')),
   ('WORKFLOW_MISMATCH',e.id IS NULL OR e.stage<>w.stage OR e.order_status<>o.order_status),
   ('MISSING_REQUEST',w.stage='WAITING_CUSTOMER_RESPONSE' AND
     ((w.request_kind='PROPOSAL' AND NOT EXISTS(SELECT FROM order_scope_offer_states s
       WHERE s.order_id=w.order_id AND s.offer_id=w.request_id AND s.state='OPEN'))
     OR (w.request_kind='INFORMATION' AND NOT EXISTS(SELECT FROM order_supplement_rounds f
       WHERE f.order_id=w.order_id AND f.id=w.request_id))))
 ) issue(code,detected)
 WHERE issue.detected AND w.stage NOT IN ('READY_FOR_QUOTATION','FINISHED')
 AND o.service_model='OBJECT_SERVICES' AND o.checklist_model='OBJECT_BASED';
