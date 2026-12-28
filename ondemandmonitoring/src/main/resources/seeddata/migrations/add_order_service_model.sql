-- M05a. Some isolated P2 tests use an id-only orders stub.
DO $$
BEGIN
 IF EXISTS (SELECT FROM information_schema.columns WHERE table_schema=current_schema()
            AND table_name='orders' AND column_name='service_id') THEN
   ALTER TABLE orders ADD COLUMN IF NOT EXISTS service_model varchar(32) NOT NULL DEFAULT 'SINGLE_SERVICE';
   IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='orders'::regclass AND conname='odms_order_service_model') THEN
     -- A new Hibernate schema uses the optional association needed for M05b.
     ALTER TABLE orders ALTER COLUMN service_id SET NOT NULL;
     ALTER TABLE orders ADD CONSTRAINT odms_order_service_model
       CHECK (service_model='SINGLE_SERVICE' AND service_id IS NOT NULL);
   END IF;
 END IF;
END $$;
