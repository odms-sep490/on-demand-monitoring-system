package com.ondemandmonitoring.order.objectservice;

import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** M05a is independent of the object wizard. M05b is never started by the application. */
@Component
@RequiredArgsConstructor
public class OrderServiceModelSchema implements ApplicationRunner {
    private final JdbcTemplate jdbc;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void run(ApplicationArguments args) throws Exception {
        boolean postgres = jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>)
            c -> "PostgreSQL".equals(c.getMetaData().getDatabaseProductName()));
        if (!postgres) return;
        jdbc.execute("SELECT pg_advisory_xact_lock(20148129)");
        jdbc.execute(new ClassPathResource("seeddata/migrations/add_order_service_model.sql")
            .getContentAsString(StandardCharsets.UTF_8));
    }
}
