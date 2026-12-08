package com.ondemandmonitoring.warehouse.config;

import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Moves legacy time windows onto their orders. */
@Component
@RequiredArgsConstructor
public class PreferredTimeSchemaUpdater implements ApplicationRunner, Ordered {
    private final DataSource dataSource;

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void run(org.springframework.boot.ApplicationArguments args) throws Exception {
        try (var connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return;
        }
        var jdbc = new JdbcTemplate(dataSource);

        jdbc.execute("ALTER TABLE IF EXISTS users ADD COLUMN IF NOT EXISTS office_maintenance boolean NOT NULL DEFAULT false");
        // Hibernate may have added the column first as nullable, which ADD COLUMN IF NOT EXISTS skips.
        jdbc.execute("UPDATE users SET office_maintenance = false WHERE office_maintenance IS NULL");
        jdbc.execute("ALTER TABLE users "
                + "ALTER COLUMN office_maintenance SET DEFAULT false, "
                + "ALTER COLUMN office_maintenance SET NOT NULL");
        new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status -> {
            jdbc.execute("ALTER TABLE orders ADD COLUMN IF NOT EXISTS start_time time, ADD COLUMN IF NOT EXISTS end_time time");
            jdbc.execute("""
                    DO $$ BEGIN
                        IF EXISTS (SELECT 1 FROM pg_attribute
                                   WHERE attrelid = 'orders'::regclass AND attname = 'preferred_time_id' AND NOT attisdropped) THEN
                            UPDATE orders o SET start_time = COALESCE(o.start_time, p.start_time),
                                                end_time = COALESCE(o.end_time, p.end_time)
                            FROM preferred_times p WHERE o.preferred_time_id = p.id;
                            ALTER TABLE orders DROP COLUMN preferred_time_id;
                        END IF;
                    END $$;
                    """);
            jdbc.execute("ALTER TABLE orders ALTER COLUMN start_time SET NOT NULL, ALTER COLUMN end_time SET NOT NULL");
            jdbc.execute("DROP TABLE IF EXISTS preferred_times");
        });
    }
}
