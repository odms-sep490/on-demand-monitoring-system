-- Apply before deploying the pre-deposit contract cancellation flow.
-- No payment history, liability decisions or existing cases are rewritten.
BEGIN;
ALTER TABLE contract_cancellations DROP CONSTRAINT IF EXISTS ck_contract_cancellation_state;
ALTER TABLE contract_cancellations ADD CONSTRAINT ck_contract_cancellation_state CHECK (
  deposit_paid >= 0 AND (
    (status = 'REVIEW_REQUIRED' AND responsibility = 'UNRESOLVED' AND decided_at IS NULL AND decided_by IS NULL)
    OR (status = 'NO_PAYMENT_DUE' AND deposit_paid = 0 AND responsibility = 'UNRESOLVED'
        AND decided_at IS NOT NULL AND decided_by IS NOT NULL)
    OR (status <> 'REVIEW_REQUIRED' AND responsibility <> 'UNRESOLVED'
        AND decided_at IS NOT NULL AND decided_by IS NOT NULL AND basis IS NOT NULL AND length(trim(basis)) >= 10)
  )
  AND (status <> 'REFUND_REQUESTED' OR (responsibility = 'SYSTEM' AND deposit_paid > 0))
  AND (status <> 'DEPOSIT_RETAINED' OR (responsibility = 'CUSTOMER' AND deposit_paid > 0))
  AND (status <> 'NO_PAYMENT_DUE' OR deposit_paid = 0)
);
COMMIT;
