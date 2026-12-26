package com.ondemandmonitoring.checklist;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.enums.MediaStatus;
import com.ondemandmonitoring.media.mapper.MediaWorkflowMapper;
import com.ondemandmonitoring.media.repository.*;
import com.ondemandmonitoring.media.service.*;
import com.ondemandmonitoring.media.service.impl.*;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.dto.request.*;
import com.ondemandmonitoring.mission.dto.response.*;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.*;
import com.ondemandmonitoring.order.enums.OrderStatus;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import jakarta.persistence.EntityManagerFactory;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual evidence/readiness/result/media-review services, JPA versions and real PostgreSQL transactions. */
@SpringJUnitConfig(ChecklistEvidenceIntegrationPostgresTest.EvidenceConfig.class)
class ChecklistEvidenceIntegrationPostgresTest extends OrderMissionPostgresTest {
    @Autowired IChecklistEvidenceService evidenceService;
    @Autowired IMissionChecklistExecutionService executionService;
    @Autowired IMissionAuthorizationService auth;
    @Autowired IMissionResultService resultService;
    @Autowired IManagerMediaApprovalService approvals;
    @Autowired MediaAssetRepository mediaRepository;
    @Autowired IMediaOrphanCleanupService orphanCleanup;
    @Autowired MediaObjectCleanupImpl objectCleanup;
    @Override @BeforeEach void prepare() {
        super.prepare(); reset(auth);
        when(auth.canViewMission(anyString())).thenReturn(true); when(auth.canExecuteMonitoringChecklist(anyString())).thenReturn(true);
        when(auth.canReviewMissionMedia(anyString())).thenReturn(true);
        when(auth.canSubmitMissionResult(anyString())).thenReturn(true);
        when(auth.canAttachChecklistEvidence(anyString())).thenReturn(true); when(auth.canDetachChecklistEvidence(anyString())).thenReturn(true);
    }
    String mission(int count) {
        var request=orderRequest(service("Evidence service")); request.setChecklistItems(java.util.stream.IntStream.range(0,count).mapToObj(i -> {
            var item = selected(null,"Historical evidence item " + i);
            item.setMinimumEvidenceCount(1);
            item.setRequiredEvidenceType(com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE_OR_VIDEO);
            return item;
        }).toList());
        String order=orderService.createOrder(request).getId();
        var user = resolver.getCurrentUser();
        when(resolver.getCurrentUserId()).thenReturn(user.getId());
        transaction.executeWithoutResult(tx->orders.findById(order).orElseThrow().setOrderStatus(OrderStatus.APPROVED));
        String mission=legacyMission(order, request(order)).getId(); setStatus(mission,MissionStatus.PENDING_REVIEW);
        transaction.executeWithoutResult(tx -> {
            var plan=missions.findById(mission).orElseThrow().getOrder().getExecutionPlan();
            plan.setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED);
            plan.setRevision(1); plan.setFinalizedAt(java.time.Instant.now());
        });
        return mission;
    }
    void setStatus(String mission,MissionStatus status) { transaction.executeWithoutResult(tx->{Mission entity=missions.findByIdForUpdate(mission).orElseThrow();entity.setStatus(status);if(status==MissionStatus.COMPLETED)entity.setCompletedAt(java.time.Instant.now());}); }
    String asset(String mission,MediaStatus status) { return asset(mission,status,"IMAGE"); }
    String asset(String mission,MediaStatus status,String mediaType) {
        String id=UUID.randomUUID().toString(),device=UUID.randomUUID().toString(),model=UUID.randomUUID().toString();var jdbc=new JdbcTemplate(dataSource);
        jdbc.update("insert into device_models(id,created_at,version,code,model_name) values (?,now(),0,?,'Test model')",model,model);
        jdbc.update("insert into devices(id,created_at,version,serial_number,name,model_id,status) values (?,now(),0,?,'Test camera',?,'AVAILABLE')",device,device,model);
        String deviceRole = jdbc.queryForObject("select count(*) from mission_device_assignments where mission_id=? and is_current and device_role='MAIN'", Integer.class, mission) == 0 ? "MAIN" : "SUPPORT";
        jdbc.update("insert into mission_device_assignments(id,created_at,version,mission_id,device_id,device_role,checkup_status,is_current) values (?,now(),0,?,?,?,'PENDING',true)",UUID.randomUUID().toString(),mission,device,deviceRole);
        String contentType = mediaType.equals("VIDEO") ? "video/mp4" : "image/jpeg";
        String filename = mediaType.equals("VIDEO") ? "capture.mp4" : "capture.jpg";
        jdbc.update("insert into drone_media(id,created_at,version,mission_id,device_id,media_type,storage_provider,original_file_name,content_type,file_size,s3_bucket,s3_key,s3_url,captured_at,media_status,source_type,validated_at,preview_selected,storage_status) values (?,now(),0,?,?,?,'S3',?,?,20,'test',?,?,now(),?,'DRONE_CAMERA',now(),false,'AVAILABLE')",id,mission,device,mediaType,filename,contentType,id,"s3://test/"+id,status.name());return id;
    }
    ChecklistExecutionResponse row(String mission) {return executionService.getByMissionId(mission).executions().getFirst();}
    void complete(String mission) {
        var row=row(mission);var request=new ChecklistExecutionUpdateRequest();request.setExpectedVersion(row.getVersion());request.setExecutionStatus(ChecklistExecutionStatus.COMPLETED);request.setAssessmentStatus(row.getAssessmentStatus());
        executionService.update(mission,row.getId(),request);
    }
    BatchChecklistEvidenceRequest attachRequest(String mission,String asset) {var row=row(mission);return new BatchChecklistEvidenceRequest(asset,List.of(new BatchChecklistEvidenceRequest.Target(row.getId(),row.getVersion())),null);}
    @Test void flightRequiresStartAndLinkedEvidenceAndReopensOnDetach() {
        String mission = mission(1);
        setStatus(mission, MissionStatus.IN_PROGRESS);
        String media = asset(mission, MediaStatus.AVAILABLE);
        assertEquals(ErrorCode.CHECKLIST_EXECUTION_TRANSITION_INVALID,
                assertThrows(ApiException.class, () -> complete(mission)).getErrorCode());
        assertEquals(ErrorCode.CHECKLIST_EXECUTION_TRANSITION_INVALID,
                assertThrows(ApiException.class, () -> evidenceService.attach(mission, attachRequest(mission, media))).getErrorCode());
        var item = row(mission);
        var start = new ChecklistExecutionUpdateRequest();
        start.setExpectedVersion(item.getVersion());
        start.setAssessmentStatus(item.getAssessmentStatus());
        start.setExecutionStatus(ChecklistExecutionStatus.IN_PROGRESS);
        executionService.update(mission, item.getId(), start);
        assertEquals(ErrorCode.CHECKLIST_NOT_READY,
                assertThrows(ApiException.class, () -> complete(mission)).getErrorCode());
        var link = evidenceService.attach(mission, attachRequest(mission, media)).getFirst();
        assertEquals(ChecklistExecutionStatus.IN_PROGRESS, row(mission).getExecutionStatus());
        complete(mission);
        var done = row(mission);
        assertEquals(ChecklistExecutionStatus.COMPLETED, done.getExecutionStatus());
        evidenceService.detach(mission, done.getId(), link.getEvidenceId(), done.getVersion(), null);
        assertEquals(ChecklistExecutionStatus.IN_PROGRESS, row(mission).getExecutionStatus());
        assertNull(row(mission).getCompletedAt());
    }

    @Test void lastDetachWaitsReattachmentCancelsAndWorkerOnlyDeletesTheUnusedFile() {
        String mission=mission(2), shared=asset(mission,MediaStatus.AVAILABLE);
        String reserve=asset(mission,MediaStatus.AVAILABLE);
        var rows=executionService.getByMissionId(mission).executions();
        var source = rows.getFirst();
        var target = rows.getLast();
        var original = attach(mission, shared, source);
        var sourceVersion = row(mission).getVersion();
        evidenceService.transfer(mission, new TransferChecklistEvidenceRequest(shared, source.getId(),
                target.getId(), sourceVersion, target.getVersion()));
        var moved = executionService.getByMissionId(mission).executions();
        assertEquals(sourceVersion + 1, moved.getFirst().getVersion());
        assertEquals(target.getVersion() + 1, moved.getLast().getVersion());
        var db=new JdbcTemplate(dataSource);
        assertNotNull(db.queryForObject("select detached_at from mission_checklist_evidence where id=?",
                java.sql.Timestamp.class, original.getEvidenceId()));
        assertNull(db.queryForObject("select orphan_cleanup_requested_at from drone_media where id=?",java.sql.Timestamp.class,shared));
        var active = moved.getLast().getEvidence().getFirst();
        assertEquals(shared, active.getMediaId());
        evidenceService.detach(mission,target.getId(),active.getEvidenceId(),moved.getLast().getVersion(),null);
        assertNotNull(db.queryForObject("select orphan_cleanup_requested_at from drone_media where id=?",java.sql.Timestamp.class,shared));
        assertEquals(0,orphanCleanup.cleanup());
        assertEquals("AVAILABLE",db.queryForObject("select storage_status from drone_media where id=?",String.class,shared));
        var replacement=evidenceService.attach(mission,attachRequest(mission,shared)).getFirst();
        assertNull(db.queryForObject("select orphan_cleanup_requested_at from drone_media where id=?",java.sql.Timestamp.class,shared));
        evidenceService.detach(mission,replacement.getExecutionId(),replacement.getEvidenceId(),row(mission).getVersion(),null);
        db.update("update drone_media set orphan_cleanup_requested_at=now()-interval '1 hour' where id=?",shared);
        assertEquals(0,orphanCleanup.cleanup()); // Only enqueues; S3 I/O is performed by the durable worker.
        assertEquals("REMOVED",db.queryForObject("select media_status from drone_media where id=?",String.class,shared));
        var storage=storageForCleanup;
        var outbox=new com.ondemandmonitoring.media.cleanup.ObjectCleanupOutbox(db,transactionManager,new com.ondemandmonitoring.media.cleanup.ObjectCleanupProperties());
        var worker=new com.ondemandmonitoring.media.cleanup.ObjectCleanupWorker(outbox,storage,
                new com.ondemandmonitoring.media.cleanup.ObjectCleanupProperties(),List.of(new MediaObjectCleanupGuard(db)));
        worker.poll();
        assertEquals(1,orphanCleanup.cleanup());
        assertEquals("DELETED",db.queryForObject("select storage_status from drone_media where id=?",String.class,shared));
        assertEquals("AVAILABLE",db.queryForObject("select storage_status from drone_media where id=?",String.class,reserve));
        assertEquals(3,db.queryForObject("select count(*) from mission_checklist_evidence where media_asset_id=? and detached_at is not null",Integer.class,shared));
        assertNotNull(db.queryForObject("select validated_at from drone_media where id=?",java.sql.Timestamp.class,shared));
        verify(storage).delete("test",shared);
        verify(storage,never()).delete("test",reserve);
    }
    @Test void historicalPublishedSnapshotPreventsCleanupAfterEveryChecklistLinkIsDetached() {
        String mission=mission(1), file=asset(mission,MediaStatus.AVAILABLE);
        var link=evidenceService.attach(mission,attachRequest(mission,file)).getFirst();
        evidenceService.detach(mission,link.getExecutionId(),link.getEvidenceId(),row(mission).getVersion(),null);
        transaction.executeWithoutResult(tx -> {
            var em=SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
            var delivery=new com.ondemandmonitoring.delivery.domain.OrderDelivery();
            delivery.setOrder(missions.findById(mission).orElseThrow().getOrder());
            delivery.setStatus(com.ondemandmonitoring.delivery.enums.DeliveryStatus.DELIVERED);
            delivery.setCreatedAt(java.time.Instant.now()); em.persist(delivery);
            var round=new com.ondemandmonitoring.delivery.domain.ResultReviewRound();
            round.setOrder(delivery.getOrder()); round.setDeliveryId(delivery.getId());
            round.setRoundNumber(1); round.setChecklistRevision(1); round.setPublishedAt(java.time.Instant.now());
            round.setStatus(com.ondemandmonitoring.delivery.enums.ResultReviewRoundStatus.SUPERSEDED);
            round.setCreatedAt(java.time.Instant.now()); em.persist(round);
            var item=new com.ondemandmonitoring.delivery.domain.ResultReviewRoundItem();
            item.setRound(round); item.setOrderChecklistItem(em.getReference(com.ondemandmonitoring.order.domain.OrderChecklistItem.class,row(mission).getOrderChecklistItemId()));
            item.setContentSnapshot("Previously delivered"); item.setCreatedAt(java.time.Instant.now()); em.persist(item);
            var published=new com.ondemandmonitoring.delivery.domain.ResultReviewRoundEvidence();
            published.setRoundItem(item); published.setMediaAsset(em.getReference(com.ondemandmonitoring.media.domain.MediaAsset.class,file));
            published.setCreatedAt(java.time.Instant.now()); em.persist(published);
        });
        var db=new JdbcTemplate(dataSource);
        db.update("update drone_media set orphan_cleanup_requested_at=now()-interval '1 hour' where id=?",file);
        assertEquals(0,orphanCleanup.cleanup());
        assertNull(db.queryForObject("select orphan_cleanup_requested_at from drone_media where id=?",java.sql.Timestamp.class,file));
        assertEquals("AVAILABLE",db.queryForObject("select storage_status from drone_media where id=?",String.class,file));
        verify(storageForCleanup,never()).delete("test",file);
    }
    @Autowired IMediaObjectStorage storageForCleanup;

    private void postflight(String mission) {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("update missions set status='IN_PROGRESS',actual_start_at=now(),actual_end_at=now(),completed_at=now() where id=?", mission);
        jdbc.update("update mission_checklist_executions set assessment_status='COMPLIANT' where mission_id=?", mission);
    }

    private void selectApproved(String mission) {
        when(auth.canSelectCustomerEvidence(mission)).thenReturn(true);
        var current = row(mission);
        evidenceService.selectForCustomer(mission, current.getId(), new ChecklistCustomerSelectionRequest(
                current.getVersion(), current.getEvidence().stream().map(e -> e.getEvidenceId()).toList(), false));
    }

    @Test void newSnapshotRequiresApprovedSelectedEvidenceBeforeConfirmation() {
        String mission=mission(1); assertEquals(2,row(mission).getEvidencePolicyVersion());
        assertEquals(1,row(mission).getMinimumEvidenceCount());
        assertEquals(com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE_OR_VIDEO,row(mission).getRequiredEvidenceType());
        assertFalse(executionService.getByMissionId(mission).checklistEvidenceReady());String media=asset(mission,MediaStatus.PENDING_MANAGER_APPROVAL);
        evidenceService.attach(mission,attachRequest(mission,media));complete(mission);
        postflight(mission);
        assertThrows(ApiException.class, () -> resultService.upsert(mission, new MissionResultRequest()));
        approvals.approve(mission, media);
        selectApproved(mission);
        assertEquals(MissionResultApprovalStatus.APPROVED, resultService.upsert(mission, new MissionResultRequest()).getApprovalStatus());
        assertThrows(ApiException.class,()->evidenceService.attach(mission,attachRequest(mission,media)));
        assertEquals(ErrorCode.CHECKLIST_EXECUTION_LOCKED, assertThrows(ApiException.class, () -> approvals.reject(mission, media)).getErrorCode());
    }
    @Test void configuredImageRequirementPropagatesToEveryMissionAndFinalApprovalRechecksIt() {
        var request = orderRequest(service("multi-mission evidence service"));
        var user = resolver.getCurrentUser();
        when(resolver.getCurrentUserId()).thenReturn(user.getId());
        var selection = selected(null, "Two images required");
        selection.setMinimumEvidenceCount(2);
        selection.setRequiredEvidenceType(com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE);
        request.setChecklistItems(List.of(selection));
        String order = orderService.createOrder(request).getId();
        var item = orderService.getOrderById(order).getChecklistItems().getFirst();
        assertEquals(2, item.getMinimumEvidenceCount());
        assertEquals(com.ondemandmonitoring.order.enums.RequiredEvidenceType.IMAGE, item.getRequiredEvidenceType());
        transaction.executeWithoutResult(tx -> orders.findById(order).orElseThrow().setOrderStatus(OrderStatus.APPROVED));
        String first = legacyMission(order, request(order)).getId();
        String second = legacyMission(order, request(order)).getId();
        setStatus(first, MissionStatus.PENDING_REVIEW); setStatus(second, MissionStatus.PENDING_REVIEW);
        assertEquals(2, row(first).getMinimumEvidenceCount());
        assertEquals(2, row(second).getMinimumEvidenceCount());
        String video = asset(first, MediaStatus.PENDING_MANAGER_APPROVAL, "VIDEO");
        assertEquals(ErrorCode.EVIDENCE_NOT_ELIGIBLE, assertThrows(ApiException.class,
                () -> evidenceService.attach(first, attachRequest(first, video))).getErrorCode());
        String image1 = asset(first, MediaStatus.PENDING_MANAGER_APPROVAL, "IMAGE");
        evidenceService.attach(first, attachRequest(first, image1));
        setStatus(first, MissionStatus.COMPLETED);
        assertThrows(ApiException.class, () -> resultService.upsert(first, new MissionResultRequest()));
        String image2 = asset(first, MediaStatus.PENDING_MANAGER_APPROVAL, "IMAGE");
        evidenceService.attach(first, new BatchChecklistEvidenceRequest(image2, List.of(
                new BatchChecklistEvidenceRequest.Target(row(first).getId(), row(first).getVersion())), null));
        complete(first);
        assertTrue(executionService.getByMissionId(first).readyForSubmission());
        postflight(first);
        approvals.approve(first, image1);
        assertThrows(ApiException.class, () -> resultService.upsert(first, new MissionResultRequest()));
        approvals.approve(first, image2);
        selectApproved(first);
        assertEquals(MissionResultApprovalStatus.APPROVED, resultService.upsert(first, new MissionResultRequest()).getApprovalStatus());
        assertFalse(executionService.getByMissionId(second).readyForSubmission());
    }

    private ChecklistEvidenceResponse attach(String mission, String media, ChecklistExecutionResponse target) {
        return evidenceService.attach(mission, new BatchChecklistEvidenceRequest(media, List.of(
                new BatchChecklistEvidenceRequest.Target(target.getId(), target.getVersion())), null)).getFirst();
    }

    @Test void exclusiveAttachRejectsMultipleTargetsAndConflictingOwner() {
        String mission = mission(2), media = asset(mission, MediaStatus.AVAILABLE);
        var rows = executionService.getByMissionId(mission).executions();
        var batch = new BatchChecklistEvidenceRequest(media, rows.stream()
                .map(r -> new BatchChecklistEvidenceRequest.Target(r.getId(), r.getVersion())).toList(), null);
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(ApiException.class,
                () -> evidenceService.attach(mission, batch)).getErrorCode());
        var db = new JdbcTemplate(dataSource);
        assertEquals(0, db.queryForObject("select count(*) from mission_checklist_evidence where media_asset_id=?", Integer.class, media));
        var link = attach(mission, media, rows.getFirst());
        assertEquals(ErrorCode.EVIDENCE_ALREADY_ATTACHED, assertThrows(ApiException.class,
                () -> attach(mission, media, rows.getLast())).getErrorCode());
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> db.update("""
                insert into mission_checklist_evidence
                    (id, created_at, version, mission_id, mission_checklist_execution_id, media_asset_id, attached_by, attached_at)
                select ?, now(), 0, mission_id, ?, media_asset_id, attached_by, now()
                from mission_checklist_evidence where id=?
                """, UUID.randomUUID().toString(), rows.getLast().getId(), link.getEvidenceId()));
        assertEquals(link.getEvidenceId(), db.queryForObject(
                "select id from mission_checklist_evidence where media_asset_id=? and detached_at is null", String.class, media));
        assertEquals(rows.getLast().getVersion(), executionService.getByMissionId(mission).executions().getLast().getVersion());
    }

    @Test void transferRequiresCurrentVersionsAndBothPermissions() {
        String mission = mission(2), media = asset(mission, MediaStatus.AVAILABLE);
        var initial = executionService.getByMissionId(mission).executions();
        var link = attach(mission, media, initial.getFirst());
        var rows = executionService.getByMissionId(mission).executions();
        var source = rows.getFirst();
        var target = rows.getLast();
        var valid = new TransferChecklistEvidenceRequest(media, source.getId(), target.getId(), source.getVersion(), target.getVersion());
        for (var stale : List.of(
                new TransferChecklistEvidenceRequest(media, source.getId(), target.getId(), initial.getFirst().getVersion(), target.getVersion()),
                new TransferChecklistEvidenceRequest(media, source.getId(), target.getId(), source.getVersion(), target.getVersion() + 1))) {
            assertEquals(ErrorCode.CONCURRENT_UPDATE, assertThrows(ApiException.class,
                    () -> evidenceService.transfer(mission, stale)).getErrorCode());
        }
        when(auth.canAttachChecklistEvidence(mission)).thenReturn(false);
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(ApiException.class,
                () -> evidenceService.transfer(mission, valid)).getErrorCode());
        when(auth.canAttachChecklistEvidence(mission)).thenReturn(true);
        when(auth.canDetachChecklistEvidence(mission)).thenReturn(false);
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(ApiException.class,
                () -> evidenceService.transfer(mission, valid)).getErrorCode());
        var after = executionService.getByMissionId(mission).executions();
        assertEquals(source.getVersion(), after.getFirst().getVersion());
        assertEquals(target.getVersion(), after.getLast().getVersion());
        assertEquals(link.getEvidenceId(), after.getFirst().getEvidence().getFirst().getEvidenceId());
        assertTrue(after.getLast().getEvidence().isEmpty());
    }

    private List<ChecklistEvidenceResponse> attachChecksumAliases(String mission, List<ChecklistExecutionResponse> rows) {
        String first = asset(mission, MediaStatus.AVAILABLE);
        String second = asset(mission, MediaStatus.AVAILABLE);
        new JdbcTemplate(dataSource).update("update drone_media set checksum_sha256=? where id in (?,?)",
                "ab".repeat(32), first, second);
        return List.of(attach(mission, first, rows.getFirst()), attach(mission, second, rows.getLast()));
    }

    @Test void deliveryAllocationIsAtomicAndConcurrentSelectionsCannotClaimTheSameSharedFile() throws Exception {
        String mission=mission(2), reserve=asset(mission,MediaStatus.AVAILABLE);
        when(auth.canSelectCustomerEvidence(mission)).thenReturn(true);
        var rows=executionService.getByMissionId(mission).executions();
        var common=attachChecksumAliases(mission,rows);
        evidenceService.attach(mission,attachRequest(mission,reserve));
        var db=new JdbcTemplate(dataSource);
        db.update("update mission_checklist_executions set execution_status='COMPLETED',assessment_status='COMPLIANT',started_at=now(),completed_at=now() where mission_id=?",mission);
        var preview=evidenceService.getCustomerAllocation(mission);
        assertTrue(preview.quantity().ready());
        db.update("update mission_checklist_executions set version=version+1 where id=?",preview.selections().getLast().executionId());
        assertEquals(ErrorCode.CONCURRENT_UPDATE,assertThrows(ApiException.class,() -> evidenceService.applyCustomerAllocation(mission,
                new MissionCustomerAllocationRequest(preview.selections(),false))).getErrorCode());
        assertEquals(0,db.queryForObject("select count(*) from mission_checklist_evidence where mission_id=? and selected_for_customer",Integer.class,mission));
        var current=evidenceService.getCustomerAllocation(mission);
        evidenceService.applyCustomerAllocation(mission,new MissionCustomerAllocationRequest(current.selections(),false));
        assertEquals(2,db.queryForObject("select count(distinct media_asset_id) from mission_checklist_evidence where mission_id=? and selected_for_customer",Integer.class,mission));
        var selected=executionService.getByMissionId(mission).executions();
        evidenceService.applyCustomerAllocation(mission,new MissionCustomerAllocationRequest(selected.stream()
                .map(row -> new MissionCustomerAllocationRequest.Selection(row.getId(),row.getVersion(),List.of())).toList(),false));
        var versions=executionService.getByMissionId(mission).executions();
        var start=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var futures=common.stream().map(link -> pool.submit(() -> {
                start.await();
                var version=versions.stream().filter(row -> row.getId().equals(link.getExecutionId())).findFirst().orElseThrow().getVersion();
                try { evidenceService.selectForCustomer(mission,link.getExecutionId(),new ChecklistCustomerSelectionRequest(version,List.of(link.getEvidenceId()),false)); return "saved"; }
                catch(ApiException e) { return e.getErrorCode().name(); }
            })).toList();
            start.countDown();
            var outcomes=new ArrayList<String>();
            for(var future:futures) outcomes.add(future.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(outcomes.contains("saved")); assertTrue(outcomes.contains("CUSTOMER_MEDIA_ALREADY_SELECTED"));
        }
        assertEquals(1,db.queryForObject("select count(*) from mission_checklist_evidence where mission_id=? and selected_for_customer",Integer.class,mission));
        assertEquals(3,db.queryForObject("select count(*) from mission_checklist_evidence where mission_id=? and detached_at is null",Integer.class,mission));
        var repair=evidenceService.getCustomerAllocation(mission);
        evidenceService.applyCustomerAllocation(mission,new MissionCustomerAllocationRequest(repair.selections(),false));
        assertTrue(executionService.getByMissionId(mission).readyForFinalApproval());
    }

    @Test void checksumAliasesRequireDistinctContentForCustomerDelivery() {
        String mission=mission(2);
        var rows=executionService.getByMissionId(mission).executions();
        attachChecksumAliases(mission, rows);
        var jdbc=new JdbcTemplate(dataSource);
        jdbc.update("update mission_checklist_executions set execution_status='COMPLETED',assessment_status='COMPLIANT',started_at=now(),completed_at=now() where mission_id=?",mission);
        jdbc.update("update mission_checklist_evidence set selected_for_customer=true where mission_id=?",mission);
        var before=executionService.getByMissionId(mission);
        assertFalse(before.readyForSubmission());assertFalse(before.readyForFinalApproval());
        assertEquals(1,before.evidenceQuantity().missingFiles());
        assertEquals(ErrorCode.EVIDENCE_MEDIA_QUANTITY_NOT_MET,assertThrows(ApiException.class,
                ()->transaction.executeWithoutResult(tx -> executionService.requireReadyForSubmission(
                        missions.findById(mission).orElseThrow()))).getErrorCode());
        assertEquals(1,before.deliveryQuantity().missingFiles());
        assertEquals(2,jdbc.queryForObject("select count(*) from mission_checklist_evidence where mission_id=?",Integer.class,mission));
        assertEquals(2,jdbc.queryForObject("select count(*) from drone_media where mission_id=?",Integer.class,mission));
        assertEquals(ErrorCode.EVIDENCE_MEDIA_QUANTITY_NOT_MET,assertThrows(ApiException.class,
                ()->transaction.executeWithoutResult(tx -> executionService.requireReadyForInspectorApproval(
                        missions.findById(mission).orElseThrow()))).getErrorCode());
        String extra=asset(mission,MediaStatus.AVAILABLE);var target=before.executions().getLast();
        evidenceService.attach(mission,new BatchChecklistEvidenceRequest(extra,List.of(new BatchChecklistEvidenceRequest.Target(target.getId(),target.getVersion())),null));
        jdbc.update("update mission_checklist_evidence set selected_for_customer=true where mission_id=?",mission);
        var after=executionService.getByMissionId(mission);
        assertTrue(after.readyForSubmission());assertTrue(after.evidenceQuantity().ready());
        assertTrue(after.deliveryQuantity().ready());
        assertTrue(after.blockingReasons().contains("CUSTOMER_MEDIA_ALREADY_SELECTED"));
        assertFalse(after.readyForFinalApproval());
        jdbc.update("update mission_checklist_evidence set selected_for_customer=false where mission_checklist_execution_id=? and media_asset_id<>?", target.getId(), extra);
        jdbc.update("update mission_checklist_executions set assessment_status='COMPLIANT' where mission_id=?",mission);
        assertTrue(executionService.getByMissionId(mission).readyForFinalApproval());
        var published=new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory))
                .getRepository(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class);
        assertTrue(published.findCurrentForOrder(missions.findById(mission).orElseThrow().getOrder().getId()).isEmpty());
    }

    @Test void concurrentDuplicateAttachIsIdempotentAndConsumesOneVersion() throws Exception {
        String mission=mission(1),media=asset(mission,MediaStatus.PENDING_MANAGER_APPROVAL);var request=attachRequest(mission,media);
        var outcomes=race(()->evidenceService.attach(mission,request));assertTrue(outcomes.stream().allMatch(List.class::isInstance));
        assertEquals(1,row(mission).getEvidence().size());assertEquals(1L,row(mission).getVersion());
    }
    @Test void rejectionInvalidatesSubmittedPackageAndExplicitResultRejectReopens() throws Exception {
String mission=mission(1),media=asset(mission,MediaStatus.PENDING_MANAGER_APPROVAL);evidenceService.attach(mission,attachRequest(mission,media));complete(mission);setStatus(mission,MissionStatus.COMPLETED);
        var calls=new AtomicInteger();race(()->calls.getAndIncrement()==0?resultService.upsert(mission,new MissionResultRequest()):approvals.reject(mission,media));
        assertFalse(executionService.getByMissionId(mission).checklistEvidenceReady());
        var jdbc=new JdbcTemplate(dataSource);var pending=jdbc.queryForList("select id from mission_results where mission_id=? and approval_status='PENDING_MANAGER_APPROVAL'",String.class,mission);
        if(!pending.isEmpty()) {assertThrows(ApiException.class,()->evidenceService.detach(mission,row(mission).getId(),row(mission).getEvidence().getFirst().getEvidenceId(),row(mission).getVersion(),null));resultService.reject(pending.getFirst(),new MissionResultReviewRequest());}
        var current=row(mission);evidenceService.detach(mission,current.getId(),current.getEvidence().getFirst().getEvidenceId(),current.getVersion(),"replace");assertTrue(row(mission).getEvidence().isEmpty());
    }
    @Test void detachAndSubmitSerializeWithoutSilentlyApprovingIncompletePackage() throws Exception {
        String mission=mission(1),media=asset(mission,MediaStatus.PENDING_MANAGER_APPROVAL);evidenceService.attach(mission,attachRequest(mission,media));complete(mission);setStatus(mission,MissionStatus.COMPLETED);
        var row=row(mission);var calls=new AtomicInteger();var outcomes=race(()->{if(calls.getAndIncrement()==0)return resultService.upsert(mission,new MissionResultRequest());evidenceService.detach(mission,row.getId(),row.getEvidence().getFirst().getEvidenceId(),row.getVersion(),null);return "detached";});
        assertEquals(1,outcomes.stream().filter(ApiException.class::isInstance).count());
    }
    @Test void finalResultApprovalRequiresPerMediaApprovalAndDoesNotPromoteMediaImplicitly() {
        String mission=mission(1),media=asset(mission,MediaStatus.PENDING_MANAGER_APPROVAL);evidenceService.attach(mission,attachRequest(mission,media));complete(mission);setStatus(mission,MissionStatus.COMPLETED);
        postflight(mission);
        assertThrows(ApiException.class, () -> resultService.upsert(mission, new MissionResultRequest()));
        assertEquals(MediaStatus.PENDING_MANAGER_APPROVAL,mediaRepository.findById(media).orElseThrow().getMediaStatus());
        approvals.approve(mission, media);
        assertThrows(ApiException.class, () -> resultService.upsert(mission, new MissionResultRequest()));
        selectApproved(mission);
        assertEquals(MissionResultApprovalStatus.APPROVED, resultService.upsert(mission, new MissionResultRequest()).getApprovalStatus());
    }
    @Configuration @Import(MissionChecklistPostgresTest.ExecutionConfig.class)
    static class EvidenceConfig {
        @Bean com.ondemandmonitoring.inspectionreport.ReportSourceGuard reportSources() { return mock(com.ondemandmonitoring.inspectionreport.ReportSourceGuard.class); }
        @Bean com.ondemandmonitoring.mission.service.impl.EvidenceHandoffPolicy evidenceHandoff() {
            return new com.ondemandmonitoring.mission.service.impl.EvidenceHandoffPolicy(
                    mock(com.ondemandmonitoring.mission.repository.MissionEvidenceSubmissionRepository.class),
                    mock(com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository.class));
        }
        @Bean com.ondemandmonitoring.mission.inspection.service.IInspectionCorrectionService correctionWorkflow() { return mock(com.ondemandmonitoring.mission.inspection.service.IInspectionCorrectionService.class); }
        // Unrelated payment/rework boundaries introduced since the original fixture.
        @Bean com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard inspectionMutation() { return mock(com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard.class); }
        @Bean com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionPolicy inspectionCorrections() { return mock(com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionPolicy.class); }
        @Bean com.ondemandmonitoring.weather.repository.MissionWeatherCheckRepository weatherChecks() { return mock(com.ondemandmonitoring.weather.repository.MissionWeatherCheckRepository.class); }
        @Bean com.ondemandmonitoring.mission.service.IMissionReworkContextSnapshotService reworkSnapshots() { return mock(com.ondemandmonitoring.mission.service.IMissionReworkContextSnapshotService.class); }
        @Bean com.ondemandmonitoring.delivery.repository.ResultRevisionCaseRepository revisionCases() { return mock(com.ondemandmonitoring.delivery.repository.ResultRevisionCaseRepository.class); }
        @Bean com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository revisionCaseItems() { return mock(com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository.class); }
        @Bean com.ondemandmonitoring.finance.repository.PaymentRepository payments() { return mock(com.ondemandmonitoring.finance.repository.PaymentRepository.class); }
        @Bean com.ondemandmonitoring.refund.service.RefundService refunds() { return mock(com.ondemandmonitoring.refund.service.RefundService.class); }

        @Bean com.ondemandmonitoring.mission.service.IMissionMediaEvidenceGuard mediaLock(MediaAssetRepository media,MissionRepository missions,MissionResultRepository results,MissionChecklistEvidenceRepository evidence,com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository published) {return new com.ondemandmonitoring.mission.service.impl.MissionMediaEvidenceGuardImpl(media,missions,results,evidence,published);}
        @Bean com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository publishedEvidence(EntityManagerFactory factory) {
            return new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(factory))
                    .getRepository(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class);
        }
        @Bean MediaUploadAttemptRepository uploadAttempts(EntityManagerFactory factory) {
            return new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(factory)).getRepository(MediaUploadAttemptRepository.class);
        }
        @Bean MediaObjectCleanupImpl objectCleanup(javax.sql.DataSource dataSource,org.springframework.transaction.PlatformTransactionManager tx) {
            return new MediaObjectCleanupImpl(new com.ondemandmonitoring.media.cleanup.ObjectCleanupOutbox(
                    new JdbcTemplate(dataSource),tx,new com.ondemandmonitoring.media.cleanup.ObjectCleanupProperties()));
        }
        @Bean IMediaOrphanCleanupService orphanCleanup(MediaAssetRepository media,MediaUploadAttemptRepository attempts,
                IMissionMediaEvidenceGuard guard,IMediaObjectStorage storage,org.springframework.transaction.PlatformTransactionManager tx,MediaObjectCleanupImpl cleanup) {
            return new MediaOrphanCleanupServiceImpl(media,attempts,guard,storage,tx,cleanup);
        }
        @Bean IManagerMediaApprovalService approvalService(MediaAssetRepository media,IMediaObjectStorage storage,com.ondemandmonitoring.mission.service.IMissionMediaEvidenceGuard lock) {
            return new ManagerMediaApprovalServiceImpl(media,
                storage,
                org.mockito.Mockito.mock(com.ondemandmonitoring.media.service.impl.MediaDerivativeServiceImpl.class),
                org.mapstruct.factory.Mappers.getMapper(MediaWorkflowMapper.class),
                lock);
        }
    }
}
