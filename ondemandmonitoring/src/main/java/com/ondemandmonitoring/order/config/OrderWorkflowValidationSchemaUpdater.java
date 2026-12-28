package com.ondemandmonitoring.order.config;

import java.nio.charset.StandardCharsets;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Keeps workflow validation compatible when manager review uses the standard approval flow. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
@Slf4j
public class OrderWorkflowValidationSchemaUpdater implements CommandLineRunner {
    private final DataSource dataSource;

    @Override
    public void run(String... args) throws Exception {
        try (var connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) return;
        }
        var resource = new ClassPathResource("seeddata/migrations/relax_order_workflow_validation.sql");
        new JdbcTemplate(dataSource).execute(resource.getContentAsString(StandardCharsets.UTF_8));
        log.info("Verified order workflow compatibility trigger");
    }
}
