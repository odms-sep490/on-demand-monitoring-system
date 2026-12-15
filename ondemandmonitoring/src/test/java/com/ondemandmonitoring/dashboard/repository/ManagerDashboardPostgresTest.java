package com.ondemandmonitoring.dashboard.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.ondemandmonitoring.finance.enums.InvoiceStatus;
import com.ondemandmonitoring.finance.enums.QuoteStatus;
import com.ondemandmonitoring.finance.repository.InvoiceRepository;
import com.ondemandmonitoring.finance.repository.QuoteRepository;
import com.ondemandmonitoring.order.enums.ChecklistPricingStatus;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.repository.OrderChecklistItemRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

/** Real PostgreSQL only; an isolated database name prevents execution against the dev database. */
@EnabledIfEnvironmentVariable(named = "ODMS_DASHBOARD_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_dashboard_verification")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManagerDashboardPostgresTest {
    final String schema = "dashboard_" + UUID.randomUUID().toString().replace("-", "");
    final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    final Instant to = Instant.parse("2026-12-07T00:00:00Z");
    JdbcTemplate jdbc;
    LocalContainerEntityManagerFactoryBean factory;
    EntityManagerFactory emf;
    EntityManager em;
    ManagerDashboardAnalyticsRepository analytics;

    @BeforeAll void connect() {
        String url = System.getenv("ODMS_DASHBOARD_TEST_JDBC_URL");
        String user = System.getenv().getOrDefault("ODMS_DASHBOARD_TEST_USER", "postgres");
        String password = System.getenv("ODMS_DASHBOARD_TEST_PASSWORD");
        var base = new DriverManagerDataSource(url, user, password);
        new JdbcTemplate(base).execute("create schema " + schema);
        var dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create table orders(id varchar primary key, order_status varchar, checklist_revision bigint, created_at timestamptz, order_code varchar)");
        jdbc.execute("create table missions(id varchar primary key, order_id varchar, status varchar, created_at timestamptz)");
        jdbc.execute("create table quotes(id varchar primary key, order_id varchar, quote_version int, checklist_revision bigint, status varchar, expires_at timestamptz, updated_at timestamptz, created_at timestamptz, total_amount numeric)");
        jdbc.execute("create table order_checklist_items(id varchar primary key, order_id varchar, checklist_revision bigint, pricing_status varchar, source_type varchar, created_at timestamptz)");
        jdbc.execute("create table invoices(id varchar primary key, order_id varchar, quote_id varchar, status varchar, deposit_status varchar, paid_amount numeric, deposit_amount numeric, contract_required boolean, contract_confirmed_at timestamptz, contract_submitted_at timestamptz, deposit_expires_at timestamptz, updated_at timestamptz)");
        jdbc.execute("create table order_contracts(id varchar primary key, invoice_id varchar, status varchar)");
        jdbc.execute("create table payments(id varchar primary key, invoice_id varchar, status varchar, payment_type varchar, currency varchar, amount numeric, paid_at timestamptz)");
        jdbc.execute("create table deposit_refunds(id varchar primary key, order_id varchar, status varchar, refunded_amount numeric, completed_at timestamptz)");
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setPackagesToScan("com.ondemandmonitoring");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.default_schema", schema));
        factory.afterPropertiesSet();
        emf = factory.getObject();
    }

    @BeforeEach void fixtures() {
        jdbc.execute("truncate orders, missions, quotes, order_checklist_items, invoices, order_contracts, payments, deposit_refunds");
        em = emf.createEntityManager();
        analytics = new ManagerDashboardAnalyticsRepository(em);
    }

    @AfterEach void closeEntityManager() { if (em != null) em.close(); }
    @AfterAll void close() {
        if (factory != null) factory.destroy();
        if (jdbc != null) jdbc.execute("drop schema " + schema + " cascade");
    }

    void order(String id, String status) {
        jdbc.update("insert into orders(id,order_status,checklist_revision,created_at) values (?, ?, 2, '2026-12-03T01:00:00Z')", id, status);
    }

    String query(Class<?> type, String method) {
        return java.util.Arrays.stream(type.getMethods()).filter(m -> m.getName().equals(method))
                .findFirst().orElseThrow().getAnnotation(Query.class).value();
    }

    @Test void orderTotalsAndDailyTrendRemainEqualWhenAnOrderHasMultipleMissions() {
        for (int i = 1; i <= 5; i++) order("o" + i, i <= 3 ? "COMPLETED" : "UNDER_REVIEW");
        jdbc.execute("insert into missions values ('m1','o1','COMPLETED',now()),('m2','o1','COMPLETED',now()),('m3','o2','COMPLETED',now()),('m4','o3','COMPLETED',now()),('m5','o3','COMPLETED',now())");
        assertThat(analytics.countOrders(from, to)).isEqualTo(5);
        assertThat(analytics.orderStatuses(from, to)).anySatisfy(p -> {
            assertThat(p.key()).isEqualTo("COMPLETED"); assertThat(p.count()).isEqualTo(3);
        });
        assertThat(analytics.orderTrend(from, to, "day")).singleElement().satisfies(p -> {
            assertThat(p.completed()).isEqualTo(3); assertThat(p.incomplete()).isEqualTo(2);
        });
    }

    @Test void missionDistributionKeepsAllCanonicalStatusesWithoutInventingCancelledMissions() {
        jdbc.execute("insert into missions values ('m1',null,'AWAITING_REVIEW',now()),('m2',null,'PENDING_REVIEW',now()),('m3',null,'PENDING_CONFIRMATION',now()),('m4',null,'CANCELLED',now())");
        assertThat(analytics.missionStatuses()).extracting(p -> p.key() + ':' + p.count())
                .containsExactlyInAnyOrder("AWAITING_REVIEW:1", "PENDING_REVIEW:1", "PENDING_CONFIRMATION:1", "CANCELLED:1");
    }

    @Test void currentPricingWorkloadExcludesOldChecklistRevisionsAndClosedOrders() {
        order("open", "UNDER_REVIEW"); order("done", "COMPLETED"); order("cancel", "CANCELLED");
        jdbc.execute("insert into order_checklist_items values ('a','open',2,'NEEDS_MANAGER_REVIEW','CUSTOMER_CUSTOM',now()),('b','open',1,'NEEDS_MANAGER_REVIEW','CUSTOMER_CUSTOM',now()),('c','done',2,'NEEDS_MANAGER_REVIEW','CUSTOMER_CUSTOM',now()),('d','cancel',2,'NEEDS_MANAGER_REVIEW','CUSTOMER_CUSTOM',now())");
        var count = em.createQuery(query(OrderChecklistItemRepository.class, "countByPricingStatusAndSourceTypeIn"), Long.class)
                .setParameter("pricingStatus", ChecklistPricingStatus.NEEDS_MANAGER_REVIEW)
                .setParameter("sourceTypes", List.of(OrderChecklistSourceType.CUSTOMER_CUSTOM)).getSingleResult();
        assertThat(count).isEqualTo(1);
    }

    @Test void waitingCustomerUsesOnlyCurrentUnexpiredQuoteOfAnOpenOrder() {
        order("open", "UNDER_REVIEW"); order("done", "COMPLETED");
        jdbc.execute("insert into quotes(id,order_id,quote_version,checklist_revision,status,expires_at) values ('old','open',1,1,'APPROVED',null),('new','open',2,2,'APPROVED','2026-12-10'),('closed','done',1,2,'APPROVED',null)");
        var q = em.createQuery(query(QuoteRepository.class, "countCurrentDashboardQuotes"), Long.class)
                .setParameter("status", QuoteStatus.APPROVED).setParameter("now", from);
        assertThat(q.getSingleResult()).isEqualTo(1);
        jdbc.execute("update quotes set expires_at = '2026-11-30' where id = 'new'");
        assertThat(q.getSingleResult()).isZero();
    }

    @Test void depositWorkloadExcludesUnverifiedExpiredPaidAndCancelledCases() {
        order("open", "APPROVED"); order("cancel", "CANCELLED");
        jdbc.execute("insert into invoices(id,order_id,status,deposit_status,paid_amount,deposit_amount,contract_required,contract_confirmed_at,deposit_expires_at) values ('eligible','open','ISSUED','WAITING_DEPOSIT',0,100,true,'2026-12-01','2026-12-09'),('unsigned','open','ISSUED','WAITING_DEPOSIT',0,100,true,null,null),('expired','open','ISSUED','WAITING_DEPOSIT',0,100,false,null,'2026-11-30'),('paid','open','ISSUED','WAITING_DEPOSIT',100,100,false,null,null),('cancelled','cancel','ISSUED','WAITING_DEPOSIT',0,100,false,null,null)");
        var count = em.createQuery(query(InvoiceRepository.class, "countWaitingDeposit"), Long.class)
                .setParameter("openStatuses", List.of(InvoiceStatus.ISSUED, InvoiceStatus.PARTIALLY_PAID))
                .setParameter("now", from).getSingleResult();
        assertThat(count).isEqualTo(1);
        assertThat(em.createQuery(query(InvoiceRepository.class, "countOrdersWithDepositPaid"), Long.class).getSingleResult()).isEqualTo(1);
    }

    @Test void rejectedContractDoesNotRemainInTheManagersVerificationQueue() {
        order("open", "APPROVED");
        jdbc.execute("insert into invoices(id,order_id,status,contract_required,contract_submitted_at,updated_at) values ('i','open','ISSUED',true,now(),now())");
        jdbc.execute("insert into order_contracts values ('c','i','CHANGES_REQUESTED')");
        String hql = query(InvoiceRepository.class, "findContractsAwaitingConfirmation").replace("select i from", "select i.id from");
        assertThat(em.createQuery(hql, String.class).getResultList()).isEmpty();
        jdbc.execute("update order_contracts set status = 'PENDING_VERIFICATION'");
        assertThat(em.createQuery(hql, String.class).getResultList()).containsExactly("i");
    }

    @Test void dailyCashFlowRetainsTheFirstPartialWeekAndRefundedPayments() {
        order("open", "COMPLETED");
        jdbc.execute("insert into invoices(id,order_id) values ('i','open')");
        jdbc.execute("insert into payments values ('p1','i','REFUNDED','DEPOSIT','VND',100,'2026-09-09T01:00:00Z'),('p2','i','SUCCESS','MISSION_PAYMENT','VND',200,'2026-10-03T01:00:00Z'),('failed','i','FAILED','DEPOSIT','VND',900,'2026-10-03T01:00:00Z')");
        jdbc.execute("insert into deposit_refunds values ('r','open','COMPLETED',40,'2026-10-04T01:00:00Z')");
        var finance = analytics.finance(Instant.parse("2026-09-09T00:00:00Z"), to, "day");
        assertThat(finance.cashFlow()).hasSize(3);
        assertThat(finance.cashFlow().stream().mapToLong(p -> p.received().longValue()).sum()).isEqualTo(300);
        assertThat(finance.cashFlow().stream().mapToLong(p -> p.refunded().longValue()).sum()).isEqualTo(40);
        assertThat(finance.recentTransactions()).hasSize(3);
    }
    @Test void allAffectedSpringDataRepositoriesValidateTheirQueryContracts() {
        var repositories = new org.springframework.data.jpa.repository.support.JpaRepositoryFactory(em);
        assertThat(repositories.getRepository(InvoiceRepository.class)).isNotNull();
        assertThat(repositories.getRepository(QuoteRepository.class)).isNotNull();
        assertThat(repositories.getRepository(OrderChecklistItemRepository.class)).isNotNull();
        assertThat(repositories.getRepository(com.ondemandmonitoring.mission.repository.MissionRepository.class)).isNotNull();
        assertThat(repositories.getRepository(com.ondemandmonitoring.finance.repository.PaymentRepository.class)).isNotNull();
        assertThat(repositories.getRepository(com.ondemandmonitoring.pricing.repository.ChecklistPricingAuditRepository.class)).isNotNull();
        assertThat(repositories.getRepository(com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository.class)).isNotNull();
    }
}
