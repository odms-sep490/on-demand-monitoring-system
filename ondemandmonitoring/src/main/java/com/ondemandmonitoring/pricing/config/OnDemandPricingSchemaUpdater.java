package com.ondemandmonitoring.pricing.config;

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

/** Ensures On-Demand 3-tier pricing schema columns and starter rules exist on PostgreSQL. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
@RequiredArgsConstructor
@Slf4j
public class OnDemandPricingSchemaUpdater implements CommandLineRunner {
    private final DataSource dataSource;

    @Override
    public void run(String... args) throws Exception {
        try (var connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) return;
        }
        var resource = new ClassPathResource("seeddata/migrations/add_on_demand_pricing_model.sql");
        new JdbcTemplate(dataSource).execute(resource.getContentAsString(StandardCharsets.UTF_8));
        log.info("Verified On-Demand 3-tier pricing schema and starter rules");
    }
}
