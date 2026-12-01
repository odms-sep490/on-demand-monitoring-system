package com.ondemandmonitoring.finance.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.audit.aspect.BusinessAuditAspect;
import com.ondemandmonitoring.audit.repository.AdminAuditLogRepository;
import com.ondemandmonitoring.audit.service.AdminAuditLogService;
import com.ondemandmonitoring.audit.service.AuditInvocationSnapshot;
import com.ondemandmonitoring.common.transaction.AfterCommitTransactions;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.persistence.EntityManagerFactory;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

@SpringJUnitConfig(PaymentAfterCommitPostgresTest.Config.class)
@EnabledIfEnvironmentVariable(named="PAYMENT_TX_TEST_JDBC_URL", matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_payment_tx_verification")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class PaymentAfterCommitPostgresTest {
    static final String SCHEMA="payment_tx_"+UUID.randomUUID().toString().replace("-","");
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager manager;
    @Autowired AfterCommitTransactions committed;
    @Autowired DeliveryMutation mutation;
    JdbcTemplate db;
    @BeforeEach void reset() {
        db=new JdbcTemplate(source);
        db.execute("create table if not exists payment_tx_probe (id varchar(40) primary key, paid boolean not null, delivered boolean not null, delivery_tx bigint)");
        db.execute("truncate payment_tx_probe,admin_audit_logs");
        db.update("insert into payment_tx_probe values ('accepted-order',false,false,null)");
    }
    @AfterAll static void dropSchema() {
        new JdbcTemplate(new DriverManagerDataSource(System.getenv("PAYMENT_TX_TEST_JDBC_URL"),System.getenv("PAYMENT_TX_TEST_DB_USER"),System.getenv("PAYMENT_TX_TEST_DB_PASSWORD")))
                .execute("drop schema "+SCHEMA+" cascade");
    }
    @Test void afterCommitStartsANewJpaTransactionAndCommitsTheRealAuditTogetherWithDelivery() {
        List<RuntimeException> failures=new ArrayList<>();
        long[] paymentTx=new long[1];
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            paymentTx[0]=db.queryForObject("select txid_current()",Long.class);
            db.update("update payment_tx_probe set paid=true where id='accepted-order'");
            committed.execute(() -> mutation.completeDelivery("accepted-order",false),failures::add);
            assertThat(db.queryForObject("select delivered from payment_tx_probe",Boolean.class)).isFalse();
        });
        assertThat(failures).isEmpty();
        assertThat(db.queryForObject("select paid and delivered from payment_tx_probe",Boolean.class)).isTrue();
        assertThat(db.queryForObject("select delivery_tx from payment_tx_probe",Long.class)).isNotEqualTo(paymentTx[0]);
        assertThat(db.queryForObject("select count(*) from admin_audit_logs",Integer.class)).isEqualTo(1);
    }
    @Test void deliveryFailureDoesNotUndoPaymentAndReplayCanFinishWithoutCreditingAgain() {
        List<RuntimeException> failures=new ArrayList<>();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            db.update("update payment_tx_probe set paid=true where id='accepted-order'");
            committed.execute(() -> mutation.completeDelivery("accepted-order",true),failures::add);
        });
        assertThat(failures).hasSize(1);
        assertThat(db.queryForObject("select paid from payment_tx_probe",Boolean.class)).isTrue();
        assertThat(db.queryForObject("select delivered from payment_tx_probe",Boolean.class)).isFalse();
        assertThat(db.queryForObject("select count(*) from admin_audit_logs",Integer.class)).isZero();
        committed.execute(() -> mutation.completeDelivery("accepted-order",false),failures::add);
        assertThat(db.queryForObject("select paid and delivered from payment_tx_probe",Boolean.class)).isTrue();
        assertThat(db.queryForObject("select count(*) from payment_tx_probe",Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("select count(*) from admin_audit_logs",Integer.class)).isEqualTo(1);
    }
    @Test void paymentRollbackDoesNotRunAnyDeliveryOrAuditWrite() {
        List<RuntimeException> failures=new ArrayList<>();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            db.update("update payment_tx_probe set paid=true where id='accepted-order'");
            committed.execute(() -> mutation.completeDelivery("accepted-order",false),failures::add);
            status.setRollbackOnly();
        });
        assertThat(failures).isEmpty();
        assertThat(db.queryForObject("select paid or delivered from payment_tx_probe",Boolean.class)).isFalse();
        assertThat(db.queryForObject("select count(*) from admin_audit_logs",Integer.class)).isZero();
    }
    public static class DeliveryMutation {
        private final JdbcTemplate db;
        DeliveryMutation(DataSource source) { db=new JdbcTemplate(source); }
        @Transactional public void completeDelivery(String orderId,boolean fail) {
            db.update("update payment_tx_probe set delivered=true,delivery_tx=txid_current() where id=?",orderId);
            if (fail) throw new IllegalStateException("Delivery temporarily unavailable");
        }
    }
    @Configuration
    @EnableTransactionManagement(order=0)
    @EnableAspectJAutoProxy(proxyTargetClass=true)
    @EnableJpaRepositories(basePackageClasses=AdminAuditLogRepository.class)
    static class Config {
        @Bean DataSource dataSource() {
            String url=System.getenv("PAYMENT_TX_TEST_JDBC_URL"),user=System.getenv("PAYMENT_TX_TEST_DB_USER"),password=System.getenv("PAYMENT_TX_TEST_DB_PASSWORD");
            new JdbcTemplate(new DriverManagerDataSource(url,user,password)).execute("create schema "+SCHEMA);
            return new DriverManagerDataSource(url+"?currentSchema="+SCHEMA,user,password);
        }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            var factory=new LocalContainerEntityManagerFactoryBean();factory.setDataSource(source);
            factory.setPackagesToScan("com.ondemandmonitoring.audit.domain");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto","create","hibernate.default_schema",SCHEMA));
            return factory;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory factory) { return new JpaTransactionManager(factory); }
        @Bean AfterCommitTransactions committed(PlatformTransactionManager manager) { return new AfterCommitTransactions(manager); }
        @Bean DeliveryMutation mutation(DataSource source) { return new DeliveryMutation(source); }
        @Bean AdminAuditLogService auditLog(AdminAuditLogRepository repository) { return new AdminAuditLogService(repository,mock(AuthenticatedUserResolver.class)); }
        @Bean BusinessAuditAspect audit(AdminAuditLogService service,PlatformTransactionManager manager) {
            return new BusinessAuditAspect(service,new AuditInvocationSnapshot(new ObjectMapper().findAndRegisterModules()),manager);
        }
    }
}
