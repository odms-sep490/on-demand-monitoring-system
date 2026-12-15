package com.ondemandmonitoring.order.config;

import com.ondemandmonitoring.order.enums.MonitoringRelationship;
import java.util.Arrays;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class MonitoringRelationshipSchemaUpdater implements CommandLineRunner {
    private final DataSource dataSource;

    @Override
    public void run(String... args) throws Exception {
        try (var connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
                return;
            }
        }
        String allowedValues = Arrays.stream(MonitoringRelationship.values())
                .map(value -> "'" + value.name() + "'")
                .collect(Collectors.joining(", "));
        // Hibernate does not widen existing enum checks during schema updates.
        new JdbcTemplate(dataSource).execute("""
                ALTER TABLE order_flight_compliance
                    DROP CONSTRAINT IF EXISTS order_flight_compliance_monitoring_relationship_check,
                    ADD CONSTRAINT order_flight_compliance_monitoring_relationship_check
                        CHECK (monitoring_relationship IN (%s))
                """.formatted(allowedValues));
    }
}
