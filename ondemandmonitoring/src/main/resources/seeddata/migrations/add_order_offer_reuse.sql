ALTER TABLE order_scope_offers ADD COLUMN IF NOT EXISTS answers jsonb NOT NULL DEFAULT '[]'::jsonb
 CHECK(jsonb_typeof(answers)='array');

-- A new customer action always has its own revision. Existing responses stay untouched.
ALTER TABLE order_scope_offer_replies
 ADD COLUMN IF NOT EXISTS source_offer uuid,
 ADD COLUMN IF NOT EXISTS source_version bigint;
DO $$
BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='order_scope_offer_replies'::regclass
                AND conname='offer_response_source') THEN
  ALTER TABLE order_scope_offer_replies
   ADD CONSTRAINT offer_response_source FOREIGN KEY(source_offer,source_version,target)
    REFERENCES order_scope_offer_replies(offer_id,version,target),
   ADD CONSTRAINT offer_source_pair CHECK(
    (source_offer IS NULL AND source_version IS NULL) OR
    (source_offer IS NOT NULL AND source_version IS NOT NULL AND source_offer<>offer_id AND decision='ACCEPT' AND submitted));
 END IF;
END $$;

-- NULL preserves offers issued before dependency snapshots were introduced.
ALTER TABLE order_scope_offers ADD COLUMN IF NOT EXISTS dependencies jsonb
 CHECK(jsonb_typeof(dependencies)='object');
CREATE OR REPLACE VIEW odms_reusable_offer_votes AS
 SELECT n.id offer_id,r.target,r.actor_id,r.note,r.offer_id source_offer,r.version source_version
 FROM order_scope_offers n
 JOIN order_scope_offers p ON p.id=n.previous_id AND p.order_id=n.order_id
  AND p.version+1=n.version AND p.scope_id=n.scope_id AND p.checklist_revision=n.checklist_revision
  AND p.review_version=n.review_version
 JOIN order_scope_offer_states s ON s.offer_id=p.id AND s.state='CHANGES'
 JOIN order_scope_offer_states active ON active.offer_id=n.id AND active.state='OPEN'
 JOIN order_scope_offer_replies r ON r.offer_id=p.id AND r.submitted AND r.decision='ACCEPT'
 WHERE n.review_version=(SELECT coalesce(max(version),0) FROM order_checklist_review_events WHERE scope_id=n.scope_id)
 AND CASE WHEN p.dependencies IS NULL OR n.dependencies IS NULL THEN p.proposed=n.proposed
          ELSE (n.dependencies->r.target)=(p.dependencies->r.target) END
 AND NOT EXISTS (SELECT FROM order_scope_offer_replies blocked
     WHERE blocked.offer_id=p.id AND blocked.submitted AND blocked.decision<>'ACCEPT'
       AND (n.dependencies->r.target->'parents') ? blocked.target)
 AND NOT EXISTS (SELECT FROM order_scope_offer_replies a WHERE a.offer_id=n.id AND a.target=r.target)
 AND NOT EXISTS (SELECT FROM order_workflow_events e WHERE e.order_id=n.order_id
     AND e.occurred_at>=s.closed_at AND e.occurred_at<n.issued_at AND e.event_type<>'REQUEST_CHANGES');
