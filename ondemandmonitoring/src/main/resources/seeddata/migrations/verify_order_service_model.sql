-- Read-only checks for both M05a and the isolated M05b experiment.
DO $$
BEGIN
 IF NOT EXISTS (SELECT FROM pg_constraint WHERE conrelid='orders'::regclass
     AND conname='odms_order_service_model' AND convalidated)
 OR NOT EXISTS (SELECT FROM pg_attribute WHERE attrelid='orders'::regclass
     AND attname='service_model' AND attnotnull)
 OR EXISTS (SELECT FROM orders WHERE service_model NOT IN ('SINGLE_SERVICE','OBJECT_SERVICES')
     OR (service_model='SINGLE_SERVICE') <> (service_id IS NOT NULL))
 THEN RAISE EXCEPTION 'Order service discriminator inconsistent'; END IF;
 IF EXISTS (SELECT FROM pg_attribute WHERE attrelid='orders'::regclass AND attname='service_id' AND NOT attnotnull) THEN
   IF NOT EXISTS (SELECT FROM pg_trigger WHERE tgrelid='orders'::regclass AND tgname='odms_model_integrity'
       AND tgdeferrable AND tginitdeferred AND tgenabled='O')
   THEN RAISE EXCEPTION 'Missing deferred order check'; END IF;
   PERFORM odms_verify_service_head(id) FROM orders;
 END IF;
END $$;
