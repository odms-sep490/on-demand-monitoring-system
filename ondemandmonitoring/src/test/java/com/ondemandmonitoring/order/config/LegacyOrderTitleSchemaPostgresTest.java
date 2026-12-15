package com.ondemandmonitoring.order.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

@EnabledIfEnvironmentVariable(named = "ODMS_POLICY_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_policy_verification")
class LegacyOrderTitleSchemaPostgresTest {
    private Connection connection;
    private String schema;
    private JdbcTemplate jdbc;
    private LegacyOrderTitleSchemaUpdater updater;

    @BeforeEach void setup() throws Exception {
        connection = DriverManager.getConnection(System.getenv("ODMS_POLICY_TEST_JDBC_URL"),
                System.getenv().getOrDefault("ODMS_POLICY_TEST_USER", "postgres"), System.getenv("ODMS_POLICY_TEST_PASSWORD"));
        schema = "legacy_title_" + UUID.randomUUID().toString().replace("-", "");
        try (var statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
            statement.execute("set search_path to " + schema);
        }
        var dataSource = new SingleConnectionDataSource(connection, true);
        jdbc = new JdbcTemplate(dataSource);
        updater = new LegacyOrderTitleSchemaUpdater(dataSource);
    }

    @AfterEach void cleanup() throws Exception {
        if (connection == null) return;
        try (var statement = connection.createStatement()) { statement.execute("drop schema " + schema + " cascade"); }
        finally { connection.close(); }
    }

    @Test void upgradesLegacyConstraintPreservingTitlesAndOtherRequiredFields() throws Exception {
        jdbc.execute("create table orders(id varchar primary key, title varchar(255) not null, order_code varchar not null)");
        jdbc.update("insert into orders values ('old', 'Historical title', 'ORD-OLD')");
        assertThatThrownBy(() -> jdbc.update("insert into orders(id,order_code) values ('before','ORD-BEFORE')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        updater.run();
        updater.run();
        jdbc.update("insert into orders(id,order_code) values ('new','ORD-NEW')");
        assertThat(jdbc.queryForObject("select title from orders where id='old'", String.class)).isEqualTo("Historical title");
        assertThat(jdbc.queryForObject("select title from orders where id='new'", String.class)).isNull();
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update("insert into orders(id) values ('invalid')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test void currentSchemaWithoutTitleIsUnchanged() throws Exception {
        jdbc.execute("create table orders(id varchar primary key)");
        updater.run();
        jdbc.update("insert into orders values ('current')");
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
    }

    @Test void missingOrdersTableIsSafe() throws Exception {
        updater.run();
        assertThat(jdbc.queryForObject("select to_regclass('orders')::text", String.class)).isNull();
    }
}
