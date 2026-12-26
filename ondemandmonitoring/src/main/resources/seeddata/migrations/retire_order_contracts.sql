-- Run once at cutover with the old writers stopped. Never delete historic documents.
BEGIN;
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM orders WHERE cancellation_reason = 'CONTRACT_REVIEW_REQUIRED') THEN
        RAISE EXCEPTION 'Resolve outstanding cancellation decisions before disabling the legacy workflow';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema='public' AND table_name='invoices' AND column_name='contract_required') THEN
        ALTER TABLE public.invoices ALTER COLUMN contract_required SET DEFAULT false;
        -- Give currently blocked customers a full payment window. Preserve running deadlines.
        UPDATE public.invoices i
           SET deposit_expires_at = CURRENT_TIMESTAMP + make_interval(hours => COALESCE(
               (SELECT deposit_payment_timeout_hours FROM public.commercial_expiration_settings WHERE id='default'), 24))
          FROM public.orders o
         WHERE o.id=i.order_id AND o.order_status='APPROVED'
           AND i.contract_required AND i.contract_confirmed_at IS NULL AND i.deposit_expires_at IS NULL
           AND i.status IN ('ISSUED','PARTIALLY_PAID') AND i.paid_amount < i.deposit_amount
           AND (i.deposit_status IS NULL OR i.deposit_status='WAITING_DEPOSIT');
    END IF;
END $$;
COMMIT;
