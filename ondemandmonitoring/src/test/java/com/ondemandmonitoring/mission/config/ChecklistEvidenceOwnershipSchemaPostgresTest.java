package com.ondemandmonitoring.mission.config;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "ODMS_CHECKLIST_TEST_JDBC_URL", matches = ".+")
class ChecklistEvidenceOwnershipSchemaPostgresTest {
    @Test
    void freshSchemaEnforcesOneActiveOwnerAndKeepsDetachedHistory() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("ODMS_CHECKLIST_TEST_JDBC_URL"),
                System.getenv("ODMS_CHECKLIST_TEST_DB_USER"), System.getenv("ODMS_CHECKLIST_TEST_DB_PASSWORD"));
             var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TEMP TABLE mission_checklist_evidence (
                        mission_id text, media_asset_id text, mission_checklist_execution_id text, detached_at timestamptz)
                    """);
            var dataSource = new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true);
            var initializer = new ChecklistEvidenceOwnershipSchemaUpdater(dataSource);
            initializer.run();
            initializer.run();
            sql.execute("INSERT INTO mission_checklist_evidence VALUES ('m','photo','a',NULL)");
            String attach = """
                    INSERT INTO mission_checklist_evidence(mission_id,media_asset_id,mission_checklist_execution_id)
                    VALUES ('m','photo','c')
                    """;
            rejected(sql, attach, "23505");
            sql.execute("UPDATE mission_checklist_evidence SET detached_at=now() WHERE mission_checklist_execution_id='a'");
            sql.execute(attach);
            rejected(sql, "UPDATE mission_checklist_evidence SET detached_at=NULL WHERE mission_checklist_execution_id='a'", "23505");
            rejected(sql, attach.replace("'c'", "'d'"), "23505");
            sql.execute(attach.replace("'m'", "'other-mission'"));
            try (var rows = sql.executeQuery("SELECT count(*) FROM mission_checklist_evidence WHERE mission_id='m'")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
            }
        }
    }

    private static void rejected(Statement statement, String sql, String state) {
        assertEquals(state, assertThrows(SQLException.class, () -> statement.execute(sql)).getSQLState());
    }
}
