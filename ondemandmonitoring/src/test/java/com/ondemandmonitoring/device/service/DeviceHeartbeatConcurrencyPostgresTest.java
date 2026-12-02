package com.ondemandmonitoring.device.service;

import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.dto.request.TelemetryRequest;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.device.repository.DeviceRepository;
import com.ondemandmonitoring.device.repository.DeviceTelemetryRepository;
import com.ondemandmonitoring.device.service.impl.DeviceTelemetryServiceImpl;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.enums.DeviceRole;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Two real PostgreSQL transactions reproduce heartbeat/postflight overlap deterministically. */
@EnabledIfEnvironmentVariable(named = "ODMS_CHECKLIST_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_checklist_verification")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeviceHeartbeatConcurrencyPostgresTest {
    final String schema = "heartbeat_verify_" + UUID.randomUUID().toString().replace("-", "");
    LocalContainerEntityManagerFactoryBean factory;
    EntityManagerFactory emf;
    TransactionTemplate transaction;
    JdbcTemplate jdbc;
    DeviceRepository devices;
    String deviceId;

    @BeforeAll void connect() {
        String url = System.getenv("ODMS_CHECKLIST_TEST_JDBC_URL");
        String user = System.getenv().getOrDefault("ODMS_CHECKLIST_TEST_DB_USER", "checklist_test");
        String password = System.getenv().getOrDefault("ODMS_CHECKLIST_TEST_DB_PASSWORD", "checklist_test_only");
        var base = new DriverManagerDataSource(url, user, password);
        new JdbcTemplate(base).execute("create schema " + schema);
        var dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema + ",public", user, password);
        jdbc = new JdbcTemplate(dataSource);
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setPackagesToScan("com.ondemandmonitoring");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create", "hibernate.default_schema", schema));
        factory.afterPropertiesSet();
        emf = factory.getObject();
        transaction = new TransactionTemplate(new JpaTransactionManager(emf));
        devices = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf))
                .getRepository(DeviceRepository.class);
    }

    @BeforeEach void device() {
        deviceId = UUID.randomUUID().toString();
        String modelId = UUID.randomUUID().toString();
        jdbc.update("insert into device_models(id,created_at,version,code,model_name) values (?,now(),0,?,'QA')", modelId, modelId);
        jdbc.update("insert into devices(id,created_at,version,serial_number,name,model_id,status) values (?,now(),0,?,'QA',?,'RETURNING')",
                deviceId, deviceId, modelId);
    }

    @AfterAll void close() {
        if (factory != null) factory.destroy();
        if (jdbc != null && schema.matches("heartbeat_verify_[a-f0-9]{32}"))
            jdbc.execute("drop schema " + schema + " cascade");
    }

    void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out coordinating database transactions"); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new AssertionError(exception); }
    }

    void heartbeat(Device device) {
        var assignments = mock(MissionDeviceAssignmentRepository.class);
        var assignment = new MissionDeviceAssignment();
        assignment.setDevice(device); assignment.setDeviceRole(DeviceRole.MAIN);
        when(assignments.findByMissionIdAndDeviceIdAndIsCurrentTrue("mission", deviceId))
                .thenReturn(Optional.of(assignment));
        var request = new TelemetryRequest(); request.setMissionId("mission"); request.setBatteryPercent(93.0);
        new DeviceTelemetryServiceImpl(assignments, mock(DeviceTelemetryRepository.class), devices).record(deviceId, request);
    }

    @Test void heartbeatBetweenPostflightReadAndFlushDoesNotRejectStatusOrLoseLastSeen() throws Exception {
        var loaded = new CountDownLatch(1); var heartbeatCommitted = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var postflight = pool.submit(() -> transaction.executeWithoutResult(tx -> {
                Device device = devices.findById(deviceId).orElseThrow();
                device.setStatus(DeviceStatus.AVAILABLE);
                loaded.countDown(); await(heartbeatCommitted);
                devices.saveAndFlush(device);
            }));
            await(loaded);
            try {
                transaction.executeWithoutResult(tx -> heartbeat(devices.findById(deviceId).orElseThrow()));
            } finally { heartbeatCommitted.countDown(); }
            postflight.get(15, TimeUnit.SECONDS);
        }
        transaction.executeWithoutResult(tx -> {
            Device saved = devices.findById(deviceId).orElseThrow();
            assertEquals(DeviceStatus.AVAILABLE, saved.getStatus());
            assertNotNull(saved.getLastSeenAt(), "Postflight must not overwrite a newer heartbeat");
            assertEquals(1L, saved.getVersion());
        });
    }

    @Test void heartbeatReadBeforePostflightCommitCannotRestoreOldDeviceStatus() throws Exception {
        var loaded = new CountDownLatch(1); var postflightCommitted = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var heartbeat = pool.submit(() -> transaction.executeWithoutResult(tx -> {
                Device stale = devices.findById(deviceId).orElseThrow();
                loaded.countDown(); await(postflightCommitted); heartbeat(stale);
            }));
            await(loaded);
            try {
                transaction.executeWithoutResult(tx -> devices.findById(deviceId).orElseThrow().setStatus(DeviceStatus.MAINTENANCE));
            } finally { postflightCommitted.countDown(); }
            heartbeat.get(15, TimeUnit.SECONDS);
        }
        transaction.executeWithoutResult(tx -> {
            Device saved = devices.findById(deviceId).orElseThrow();
            assertEquals(DeviceStatus.MAINTENANCE, saved.getStatus());
            assertNotNull(saved.getLastSeenAt()); assertEquals(1L, saved.getVersion());
        });
    }

    @Test void heartbeatIsMonotonicAndDoesNotChangeBusinessVersion() {
        var newer = LocalDateTime.of(2026, 11, 29, 12, 0);
        transaction.executeWithoutResult(tx -> {
            assertEquals(1, devices.touchLastSeenAt(deviceId, newer));
            assertEquals(0, devices.touchLastSeenAt(deviceId, newer.minusSeconds(1)));
            Device saved = devices.findById(deviceId).orElseThrow();
            assertEquals(newer, saved.getLastSeenAt()); assertEquals(0L, saved.getVersion());
        });
    }

    @Test void concurrentBusinessChangesStillRejectStaleVersion() throws Exception {
        var loaded = new CountDownLatch(1); var committed = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var staleWriter = pool.submit(() -> transaction.executeWithoutResult(tx -> {
                Device stale = devices.findById(deviceId).orElseThrow();
                loaded.countDown(); await(committed); stale.setStatus(DeviceStatus.AVAILABLE); devices.saveAndFlush(stale);
            }));
            await(loaded);
            try { transaction.executeWithoutResult(tx -> devices.findById(deviceId).orElseThrow().setStatus(DeviceStatus.MAINTENANCE)); }
            finally { committed.countDown(); }
            var failure = assertThrows(ExecutionException.class, () -> staleWriter.get(15, TimeUnit.SECONDS));
            assertInstanceOf(jakarta.persistence.OptimisticLockException.class, failure.getCause());
        }
        assertEquals("MAINTENANCE", jdbc.queryForObject("select status from devices where id=?", String.class, deviceId));
    }
}
