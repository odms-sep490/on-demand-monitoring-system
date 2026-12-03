package com.ondemandmonitoring.mission.config;

import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Installs the active-ownership index PostgreSQL requires after Hibernate creates the table. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class ChecklistEvidenceOwnershipSchemaUpdater implements CommandLineRunner {
    private final DataSource dataSource;

    @Override
    public void run(String... args) throws Exception {
        try (var connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
                return;
            }
        }
        new JdbcTemplate(dataSource).execute("""
                CREATE UNIQUE INDEX IF NOT EXISTS uk_evidence_active_media
                ON mission_checklist_evidence (mission_id, media_asset_id)
                WHERE detached_at IS NULL
                """);
    }
}
