package com.ondemandmonitoring.checklist;

import com.fasterxml.jackson.databind.ObjectMapper;
import static com.ondemandmonitoring.checklist.ChecklistPostgresTest.SCHEMA;
import com.ondemandmonitoring.ai.client.OpenRouterFixture;
import com.ondemandmonitoring.aiops.config.AiModelSeedDataInitializer;
import com.ondemandmonitoring.aiops.service.ChecklistVisionIncidentService;
import com.ondemandmonitoring.aiops.service.ChecklistVisionRuntime;
import com.ondemandmonitoring.prompt.PromptManagementService;
import com.ondemandmonitoring.prompt.PromptTemplateRenderer;
import com.ondemandmonitoring.checklist.config.ChecklistDefaultSeedInitializer;
import com.ondemandmonitoring.checklist.config.ChecklistDefaults;
import com.ondemandmonitoring.checklist.config.ChecklistDefaultPricing;
import com.ondemandmonitoring.checklist.config.ChecklistPricingSeedInitializer;
import com.ondemandmonitoring.checklist.dto.request.ChecklistRequest;
import com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository;
import com.ondemandmonitoring.imagequality.DeliveryImageQualityReader;
import com.ondemandmonitoring.media.enums.MediaDerivativeStatus;
import com.ondemandmonitoring.media.enums.MediaStatus;
import com.ondemandmonitoring.media.repository.MediaAssetRepository;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.media.service.impl.MediaDerivativeServiceImpl;
import com.ondemandmonitoring.mission.controller.ChecklistEvidenceController;
import com.ondemandmonitoring.mission.dto.request.ChecklistExecutionUpdateRequest;
import com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus;
import com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.mapper.ChecklistEvidenceMapper;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.IChecklistEvidenceService;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import com.ondemandmonitoring.mission.service.impl.*;
import com.ondemandmonitoring.order.enums.ExecutionPlanStatus;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.persistence.EntityManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mapstruct.factory.Mappers;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Use the existing evidence fixture without inheriting its test cases. */
@SpringJUnitConfig(ChecklistVisionPostgresTest.VisionConfig.class)
@EnabledIfEnvironmentVariable(named = "ODMS_CHECKLIST_TEST_JDBC_URL",
        matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_checklist_verification")
@org.springframework.test.annotation.DirtiesContext
class ChecklistVisionPostgresTest {
    @org.springframework.beans.factory.annotation.Autowired
    ChecklistEvidenceIntegrationPostgresTest fixture;

    @org.junit.jupiter.api.AfterEach void cleanup() { fixture.cleanup(); }

    @Test
    void seedsUniqueCatalogAndAssessesPersistedOrderSnapshotsThroughInspectorEndpoint() throws Exception {
        fixture.prepare();
        fixture.service("Giám sát công trình");
        fixture.transaction.executeWithoutResult(tx -> {
            var seed = new ChecklistDefaultSeedInitializer(fixture.services, fixture.definitions, fixture.links);
            seed.run(null);
            seed.run(null);
        });
        var jdbc = new JdbcTemplate(fixture.dataSource);
        assertEquals(21L, fixture.definitions.count());
        assertEquals(21L, jdbc.queryForObject(
                "select count(distinct normalized_content) from checklist_definitions", Long.class));
        assertEquals(0, jdbc.queryForObject("""
                select count(*) from (
                    select normalized_content from checklist_definitions
                    group by normalized_content having count(*) > 1
                ) duplicates
                """, Integer.class));
        var seeded = fixture.definitions.findBySeedCode(ChecklistDefaults.code(20)).orElseThrow();
        assertEquals("Chụp ảnh các mặt ngoài công trình", seeded.getContent());
        assertFalse(seeded.getImageAssessmentCriteria().isEmpty());
        fixture.transaction.executeWithoutResult(tx ->
                new ChecklistPricingSeedInitializer(fixture.definitions, defaultPrices).run(null));
        String seedService = fixture.service("Seed photo criteria QA");
        for (int number = 1; number <= ChecklistDefaults.CONTENTS.size(); number++) {
            var definition = fixture.definitions.findBySeedCode(ChecklistDefaults.code(number)).orElseThrow();
            if (ChecklistDefaultPricing.forNumber(number).includedImages() > 0) {
                assertFalse(definition.getImageAssessmentCriteria().isEmpty(), definition.getSeedCode());
                fixture.assignments.assign(seedService, fixture.assignment(definition.getId(), number));
            } else {
                assertNull(definition.getImageAssessmentCriteria());
            }
        }

        String serviceId = fixture.service("AI snapshot QA");
        String originalCriterion = "A black rectangle is visible on a white background.";
        String updatedCriterion = "A large red triangle is visible on the white background.";
        var configuration = new ChecklistRequest();
        configuration.setContent("Photograph the test target");
        configuration.setBasePrice(BigDecimal.valueOf(100000));
        configuration.setStandardAreaM2(BigDecimal.valueOf(500000));
        configuration.setIncludedImageCount(1);
        configuration.setImageAssessmentCriteria(List.of(originalCriterion));
        String checklistId = fixture.catalog.create(configuration).getId();
        fixture.assignments.assign(serviceId, fixture.assignment(checklistId, 0));

        var request = fixture.orderRequest(serviceId);
        String originalOrder = fixture.orderService.createOrder(request).getId();
        String originalItem = fixture.snapshots.findAllByOrderIdOrderByDisplayOrderAscIdAsc(originalOrder).getFirst().getId();
        configuration.setImageAssessmentCriteria(List.of(updatedCriterion));
        fixture.catalog.update(checklistId, configuration);
        String updatedOrder = fixture.orderService.createOrder(request).getId();
        var updatedItem = fixture.snapshots.findAllByOrderIdOrderByDisplayOrderAscIdAsc(updatedOrder).getFirst();
        assertEquals(List.of(originalCriterion), fixture.snapshots.findById(originalItem).orElseThrow().getImageAssessmentCriteriaSnapshot());
        assertEquals(List.of(updatedCriterion), updatedItem.getImageAssessmentCriteriaSnapshot());
        assertEquals(originalCriterion, jdbc.queryForObject(
                "select image_assessment_criteria_snapshot ->> 0 from order_checklist_items where id=?",
                String.class, originalItem));
        assertEquals(updatedCriterion, jdbc.queryForObject(
                "select image_assessment_criteria ->> 0 from checklist_definitions where id=?",
                String.class, checklistId));
        request.setServiceId(seedService);
        when(fixture.serviceDeliverables.existsByServiceIdAndDeliverableTypeId(eq(seedService), anyString()))
                .thenReturn(true);
        String seedOrder = fixture.orderService.createOrder(request).getId();
        var seedSnapshots = fixture.snapshots.findAllByOrderIdOrderByDisplayOrderAscIdAsc(seedOrder);
        assertEquals(20, seedSnapshots.size());
        fixture.transaction.executeWithoutResult(tx -> {
            for (var snapshot : fixture.snapshots.findAllByOrderIdOrderByDisplayOrderAscIdAsc(seedOrder)) {
                assertFalse(snapshot.getImageAssessmentCriteriaSnapshot().isEmpty());
                assertEquals(snapshot.getSourceChecklist().getImageAssessmentCriteria(),
                        snapshot.getImageAssessmentCriteriaSnapshot());
            }
        });

        byte[] jpeg = targetJpeg();
        when(storage.open("test", "qa-preview.jpg")).thenAnswer(call ->
                new IMediaObjectStorage.StoredObjectStream(new ByteArrayInputStream(jpeg),
                        (long) jpeg.length, "image/jpeg"));
        var mapper = new ObjectMapper();
        var auditDb = isolatedAuditDatabase();
        new AiModelSeedDataInitializer(auditDb).run(null);
        var runtime = new ChecklistVisionRuntime(auditDb, mapper);
        var incidentBeans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        incidentBeans.addBean("incidents", new ChecklistVisionIncidentService(auditDb));
        ReflectionTestUtils.setField(runtime, "incidents", incidentBeans.getBeanProvider(ChecklistVisionIncidentService.class));
        var prompts = new PromptManagementService(auditDb, mapper, new PromptTemplateRenderer(), fixture.resolver,
                mock(com.ondemandmonitoring.aiops.service.IAiOperationsService.class),
                mock(com.ondemandmonitoring.prompt.PromptRuntimeModelResolver.class));
        prompts.ensureSchema();
        var activePrompt = prompts.resolve("checklist.image-vision.system", java.util.Map.of());
        var router = new OpenRouterFixture();
        var vision = router.client;
        ReflectionTestUtils.setField(vision, "runtime", runtime);
        ReflectionTestUtils.setField(vision, "promptManagement", prompts);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("inspector", "unused",
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_INSPECTOR"))));
        try {
            var settingsRepository = new JpaRepositoryFactory(
                    SharedEntityManagerCreator.createSharedEntityManager(fixture.entityManagerFactory))
                    .getRepository(com.ondemandmonitoring.ai.repository.ChecklistImageAiSettingsRepository.class);
            var settings = new com.ondemandmonitoring.ai.service.ChecklistImageAiSettingsService(
                    settingsRepository, vision, Clock.systemUTC());
            var assessment = new ChecklistImageContentAssessmentService(
                    fixture.evidenceService, storage, vision, fixture.resolver, Clock.systemUTC(), settings);
            ReflectionTestUtils.setField(assessment, "runtime", runtime);
            var mvc = MockMvcBuilders.standaloneSetup(new ChecklistEvidenceController(fixture.evidenceService, assessment, new com.ondemandmonitoring.mission.service.impl.ChecklistDeliverySuggestionService(fixture.evidenceService, mock(com.ondemandmonitoring.imagequality.DeliveryImageQualityReader.class), mock(com.ondemandmonitoring.imagequality.ImageQualityService.class))))
                    .setControllerAdvice(new com.ondemandmonitoring.common.exception.GlobalExceptionHandler()).build();
            for (String orderId : List.of(originalOrder, updatedOrder)) {
                fixture.transaction.executeWithoutResult(tx -> {
                    var order = fixture.orders.findById(orderId).orElseThrow();
                    order.getExecutionPlan().setStatus(ExecutionPlanStatus.FINALIZED);
                    order.getExecutionPlan().setRevision(1);
                    order.getExecutionPlan().setFinalizedAt(java.time.Instant.now());
                    order.getExecutionPlan().setFinalizedBy(fixture.resolver.getCurrentUser().getId());
                });
                String missionId = fixture.legacyMission(orderId, fixture.request(orderId)).getId();
                fixture.setStatus(missionId, MissionStatus.PENDING_REVIEW);
                when(fixture.auth.canSelectCustomerEvidence(missionId)).thenReturn(true);
                when(fixture.auth.canAssessMonitoringChecklist(missionId)).thenReturn(true);
                String inspectorId = fixture.resolver.getCurrentUser().getId();
                when(fixture.resolver.getCurrentUserId()).thenReturn(inspectorId);
                String mediaId = fixture.asset(missionId, MediaStatus.AVAILABLE);
                fixture.transaction.executeWithoutResult(tx -> {
                    var media = fixture.mediaRepository.findById(mediaId).orElseThrow();
                    media.setDerivativeStatus(MediaDerivativeStatus.READY);
                    media.setPreviewKey("qa-preview.jpg");
                    media.setPreviewSizeBytes((long) jpeg.length);
                });
                String evidenceId = fixture.evidenceService.attach(missionId, fixture.attachRequest(missionId, mediaId)).getFirst().getEvidenceId();
                var execution = fixture.row(missionId);
                var review = new ChecklistExecutionUpdateRequest();
                review.setExpectedVersion(execution.getVersion());
                review.setExecutionStatus(ChecklistExecutionStatus.COMPLETED);
                review.setAssessmentStatus(ChecklistAssessmentStatus.COMPLIANT);
                review.setAssessmentNote("QA Inspector reviewed the target.");
                fixture.executionService.update(missionId, execution.getId(), review);
                execution = fixture.row(missionId);
                String executionId = execution.getId();
                var assessmentRequest = new com.ondemandmonitoring.mission.dto.request.ChecklistImageContentAssessmentRequest(
                        execution.getVersion(), "en");
                var savedCriteria = fixture.snapshots.findById(originalItem).orElseThrow().getImageAssessmentCriteriaSnapshot();
                fixture.transaction.executeWithoutResult(tx -> settings.update(
                        new com.ondemandmonitoring.ai.service.ChecklistImageAiSettingsService.UpdateRequest(
                                false, settings.current().version()), inspectorId));
                assertFalse(assessment.available());
                int auditsBefore = auditCount(auditDb);
                var blocked = mvc.perform(post("/api/missions/{mission}/checklist-executions/{execution}/evidence/{evidence}/content-assessment",
                                missionId, executionId, evidenceId).contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsBytes(assessmentRequest)))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.success").value(false)).andReturn();
                assertEquals(auditsBefore + 1, auditCount(auditDb), "One audit for the disabled HTTP request");
                String blockedTrace = blocked.getResponse().getHeader("X-Correlation-ID");
                assertNotNull(blockedTrace);
                var blockedAudit = auditDb.queryForMap("SELECT * FROM ai_execution_audits WHERE trace_id=?", blockedTrace);
                assertEquals("BLOCK", blockedAudit.get("security_decision"));
                assertEquals("None", blockedAudit.get("inference_device"));
                assertEquals(409, blockedAudit.get("http_status"));
                var security = auditDb.queryForMap("SELECT * FROM ai_security_events WHERE trace_id=?", blockedTrace);
                assertEquals("BLOCK", security.get("decision"));
                assertEquals("CHECKLIST_VISION_GUARDRAIL", security.get("event_type"));
                assertEquals("CHECKLIST_IMAGE_ASSESSMENT_DISABLED", security.get("summary"));
                assertEquals(0, auditDb.queryForObject("SELECT count(*) FROM ai_incidents", Integer.class));
                fixture.transaction.executeWithoutResult(tx -> settings.update(
                        new com.ondemandmonitoring.ai.service.ChecklistImageAiSettingsService.UpdateRequest(
                                true, settings.current().version()), inspectorId));
                var switchOff = new ChecklistRequest();
                switchOff.setContent(configuration.getContent());
                switchOff.setImageAssessmentEnabled(false);
                fixture.catalog.update(checklistId, switchOff);
                auditsBefore = auditCount(auditDb);
                assertEquals(com.ondemandmonitoring.common.exception.ErrorCode.CHECKLIST_IMAGE_ASSESSMENT_DISABLED,
                        assertThrows(com.ondemandmonitoring.common.exception.ApiException.class,
                                () -> assessment.assess(missionId, executionId, evidenceId, assessmentRequest)).getErrorCode());
                assertEquals(auditsBefore + 1, auditCount(auditDb), "One audit for the disabled catalog request");
                assertEquals(savedCriteria, fixture.snapshots.findById(originalItem).orElseThrow().getImageAssessmentCriteriaSnapshot());
                switchOff.setImageAssessmentEnabled(true);
                fixture.catalog.update(checklistId, switchOff);
                String expectedCriterion = orderId.equals(originalOrder) ? originalCriterion : updatedCriterion;
                auditsBefore = auditCount(auditDb);
                String expectedVerdict = orderId.equals(originalOrder) ? "MATCH" : "MISMATCH";
                router.respond(expectedCriterion, "PHOTO_1", expectedCriterion, expectedVerdict,
                        "A black rectangle is visible on white.");
                var result = mvc.perform(post("/api/missions/{mission}/checklist-executions/{execution}/evidence/{evidence}/content-assessment",
                                missionId, execution.getId(), evidenceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new ObjectMapper().writeValueAsBytes(
                                new com.ondemandmonitoring.mission.dto.request.ChecklistImageContentAssessmentRequest(
                                        execution.getVersion(), "en"))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.success").value(true))
                        .andExpect(jsonPath("$.data.evidenceId").value(evidenceId))
                        .andExpect(jsonPath("$.data.criteria[0].code").value("PHOTO_1"))
                        .andExpect(jsonPath("$.data.criteria[0].label").value(expectedCriterion))
                        .andExpect(jsonPath("$.data.criteria[0].observation").isNotEmpty())
                        .andExpect(jsonPath("$.data.verdict").value(expectedVerdict))
                        .andReturn();
                assertEquals(auditsBefore + 1, auditCount(auditDb), "Nested client/assessment must not duplicate the audit");
                String trace = result.getResponse().getHeader("X-Correlation-ID");
                assertNotNull(trace);
                var audit = auditDb.queryForMap("SELECT * FROM ai_execution_audits WHERE trace_id=?", trace);
                assertEquals(inspectorId, audit.get("user_id"));
                assertEquals("INSPECTOR", audit.get("user_role"));
                assertEquals(missionId, audit.get("resource_id"));
                assertEquals(executionId, audit.get("input_ref"));
                assertEquals(evidenceId, audit.get("output_ref"));
                assertEquals("CHECKLIST_VISION", audit.get("feature"));
                assertEquals(ChecklistVisionRuntime.MODEL_CODE, audit.get("model_code"));
                assertEquals("ALLOW", audit.get("security_decision"));
                assertEquals("Provider", audit.get("inference_device"));
                assertEquals(200, audit.get("http_status"));
                assertEquals("v" + activePrompt.versionNumber(), audit.get("prompt_version"));
                assertEquals(false, audit.get("fallback_used"));
                var span = mapper.readTree(audit.get("spans_json").toString()).get(0);
                assertEquals(activePrompt.versionId(), span.path("versionId").asText());
                assertEquals(activePrompt.contentHash(), span.path("contentHash").asText());
                assertEquals(expectedVerdict, span.path("status").asText());
                assertFalse(audit.get("spans_json").toString().contains(expectedCriterion));
                assertEquals(0, auditDb.queryForObject("SELECT count(*) FROM ai_security_events WHERE trace_id=?", Integer.class, trace));
                assertEquals(0, auditDb.queryForObject("SELECT count(*) FROM ai_incidents", Integer.class),
                        "A valid MISMATCH is a checklist finding, never a provider incident");
                assertEquals(auditCount(auditDb), auditDb.queryForObject(
                        "SELECT count(DISTINCT trace_id) FROM ai_execution_audits", Integer.class));
            }
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            router.close();
        }
    }

    private JdbcTemplate isolatedAuditDatabase() {
        // PromptManagementService owns runtime DDL. Exclude the public fallback so IF NOT EXISTS
        // cannot reuse an application registry table outside this disposable schema.
        var source = (org.springframework.jdbc.datasource.DriverManagerDataSource) fixture.dataSource;
        assertTrue(SCHEMA.matches("checklist_verify_[a-f0-9]{32}"));
        var isolated = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                source.getUrl().replace(",public", ""), source.getUsername(), source.getPassword());
        var jdbc = new JdbcTemplate(isolated);
        assertEquals(SCHEMA, jdbc.queryForObject("SELECT current_schema()", String.class));
        return jdbc;
    }

    private int auditCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT count(*) FROM ai_execution_audits", Integer.class);
    }

    @org.springframework.beans.factory.annotation.Autowired
    IMediaObjectStorage storage;

    @org.springframework.beans.factory.annotation.Autowired
    com.ondemandmonitoring.pricing.service.ServiceDefaultPriceService defaultPrices;

    private static byte[] targetJpeg() throws java.io.IOException {
        var image = new java.awt.image.BufferedImage(320, 200, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fillRect(0, 0, 320, 200);
            graphics.setColor(java.awt.Color.BLACK);
            graphics.fillRect(60, 60, 200, 80);
        } finally {
            graphics.dispose();
        }
        var output = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "jpeg", output);
        return output.toByteArray();
    }

    @Configuration
    @Import(ChecklistEvidenceIntegrationPostgresTest.EvidenceConfig.class)
    static class VisionConfig {
        @Bean ChecklistEvidenceIntegrationPostgresTest fixture() {
            return new ChecklistEvidenceIntegrationPostgresTest();
        }

        @Bean @Primary
        IChecklistEvidenceService visionEvidence(EntityManagerFactory factory, OrderRepository orders,
                MissionRepository missions, MissionChecklistExecutionRepository executions,
                MissionChecklistEvidenceRepository evidence, MediaAssetRepository media,
                MissionResultRepository results, IMissionAuthorizationService auth,
                AuthenticatedUserResolver resolver, IMediaObjectStorage storage, javax.sql.DataSource dataSource) {
            var repositories = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(factory));
            return new ChecklistEvidenceServiceImpl(missions, executions, evidence, media, results, auth, resolver,
                    new ChecklistEvidencePolicy(), Mappers.getMapper(ChecklistEvidenceMapper.class),
                    storage, mock(MediaDerivativeServiceImpl.class), orders,
                    repositories.getRepository(ResultReviewRoundEvidenceRepository.class),
                    new ChecklistDeliverySuggestionPolicy(new DeliveryImageQualityReader(
                            new NamedParameterJdbcTemplate(dataSource))));
        }
    }
}
