package com.ondemandmonitoring.order.config;

import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Moves legacy OTHER values into the single flight_purpose column. */
@Component
@RequiredArgsConstructor
public class FlightPurposeSchemaUpdater implements ApplicationRunner, Ordered {
    private final DataSource dataSource;

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        try (var connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
        }
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("ALTER TABLE IF EXISTS orders ALTER COLUMN flight_purpose TYPE varchar(200)");
        jdbc.execute("DO $$ DECLARE constraint_name text; BEGIN "
                + "FOR constraint_name IN SELECT conname FROM pg_constraint "
                + "WHERE conrelid = 'orders'::regclass AND contype = 'c' "
                + "AND pg_get_constraintdef(oid) LIKE '%flight_purpose%' LOOP "
                + "EXECUTE format('ALTER TABLE orders DROP CONSTRAINT %I', constraint_name); "
                + "END LOOP; END $$");
        jdbc.execute("DO $$ BEGIN IF EXISTS (SELECT 1 FROM information_schema.columns "
                + "WHERE table_name = 'orders' AND column_name = 'other_flight_purpose') THEN "
                + "UPDATE orders SET flight_purpose = other_flight_purpose "
                + "WHERE flight_purpose = 'OTHER' AND NULLIF(BTRIM(other_flight_purpose), '') IS NOT NULL; "
                + "END IF; END $$");
        jdbc.execute("ALTER TABLE IF EXISTS orders DROP COLUMN IF EXISTS other_flight_purpose");
    }
}
