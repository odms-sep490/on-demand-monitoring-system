package com.ondemandmonitoring.order.policy;

import static org.assertj.core.api.Assertions.assertThat;
import java.sql.*;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;

@EnabledIfEnvironmentVariable(named = "ODMS_POLICY_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_policy_verification")
class OrderPolicyMigrationPostgresTest {
    Connection connection;
    String schema;
    @BeforeEach void setup() throws Exception {
        connection = DriverManager.getConnection(System.getenv("ODMS_POLICY_TEST_JDBC_URL"),
                System.getenv().getOrDefault("ODMS_POLICY_TEST_USER", "postgres"), System.getenv("ODMS_POLICY_TEST_PASSWORD"));
        schema = "policy_" + UUID.randomUUID().toString().replace("-", "");
        try (var statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
            statement.execute("set search_path to " + schema);
            statement.execute("create table orders(id varchar primary key, terms_accepted_at timestamp with time zone)");
            statement.execute("insert into orders values ('legacy', '2026-11-01T01:00:00Z')");
        }
        migrate();
    }
    void migrate() throws Exception {
        try (var input = new ClassPathResource("seeddata/migrations/add_order_policy_acceptance.sql").getInputStream();
             var statement = connection.createStatement()) {
            for (String sql : new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split(";"))
                if (!sql.isBlank()) statement.execute(sql);
        }
    }
    @AfterEach void cleanup() throws Exception {
        if (connection == null) return;
        try (var statement = connection.createStatement()) { statement.execute("drop schema " + schema + " cascade"); }
        finally { connection.close(); }
    }
    @Test void migrationIsRepeatableAndDoesNotFabricateConsentForExistingOrders() throws Exception {
        migrate();
        try (var statement = connection.createStatement(); var row = statement.executeQuery("select terms_accepted_at, policy_version, policy_snapshot from orders where id='legacy'")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getTimestamp(1).toInstant()).isEqualTo(Instant.parse("2026-11-01T01:00:00Z"));
            assertThat(row.getObject(2)).isNull(); assertThat(row.getObject(3)).isNull();
        }
    }
    @Test void migratedColumnsPreserveTheExactServerAcceptanceSnapshot() throws Exception {
        var service = new OrderPolicyService(Clock.fixed(Instant.parse("2026-12-06T03:04:05Z"), ZoneOffset.UTC));
        var catalog = service.current();
        var accepted = service.accept(new OrderPolicyReference(catalog.version(), catalog.contentHash(), "vi"), "authenticated-account");
        try (var statement = connection.prepareStatement("insert into orders(id,terms_accepted_at,policy_version,policy_content_hash,policy_locale,policy_accepted_by,policy_accepted_at,policy_snapshot) values ('new',?,?,?,?,?,?,?)")) {
            statement.setTimestamp(1, Timestamp.from(accepted.getAcceptedAt()));
            statement.setString(2, accepted.getVersion()); statement.setString(3, accepted.getContentHash());
            statement.setString(4, accepted.getLocale()); statement.setString(5, accepted.getAcceptedBy());
            statement.setTimestamp(6, Timestamp.from(accepted.getAcceptedAt())); statement.setString(7, accepted.getSnapshot());
            statement.executeUpdate();
        }
        try (var statement = connection.createStatement(); var row = statement.executeQuery("select policy_accepted_by,policy_accepted_at,policy_snapshot,policy_content_hash from orders where id='new'")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getString(1)).isEqualTo("authenticated-account");
            assertThat(row.getTimestamp(2).toInstant()).isEqualTo(accepted.getAcceptedAt());
            assertThat(row.getString(3)).isEqualTo(accepted.getSnapshot());
            assertThat(row.getString(4)).isEqualTo(catalog.contentHash());
        }
    }
}
