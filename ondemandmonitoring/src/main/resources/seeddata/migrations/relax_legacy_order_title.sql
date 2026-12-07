-- The current Order model no longer maps title. Preserve historical values,
-- but allow inserts that correctly omit this retired column.
DO $$
BEGIN
  IF to_regclass('orders') IS NOT NULL THEN
    IF EXISTS (
      SELECT 1 FROM pg_attribute
      WHERE attrelid = to_regclass('orders')
        AND attname = 'title'
        AND NOT attisdropped
        AND attnotnull
    ) THEN
      ALTER TABLE orders ALTER COLUMN title DROP NOT NULL;
    END IF;
  END IF;
END $$;
