package com.ondemandmonitoring.mission.service;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.domain.*;
import com.ondemandmonitoring.media.enums.MediaStatus;
import com.ondemandmonitoring.media.repository.MediaAssetRepository;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.dto.request.BatchChecklistEvidenceRequest;
import com.ondemandmonitoring.order.enums.RequiredEvidenceType;
import com.ondemandmonitoring.mission.dto.request.TransferChecklistEvidenceRequest;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.mapper.ChecklistEvidenceMapper;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.impl.*;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChecklistEvidenceServiceTest {
    MissionRepository missions = mock(MissionRepository.class);
    MissionChecklistExecutionRepository executions = mock(MissionChecklistExecutionRepository.class);
    MissionChecklistEvidenceRepository links = mock(MissionChecklistEvidenceRepository.class);
    MediaAssetRepository media = mock(MediaAssetRepository.class);
    MissionResultRepository results = mock(MissionResultRepository.class);
    IMissionAuthorizationService auth = mock(IMissionAuthorizationService.class);
    AuthenticatedUserResolver actor = mock(AuthenticatedUserResolver.class);
    IMediaObjectStorage storage = mock(IMediaObjectStorage.class);
    ChecklistEvidencePolicy policy = new ChecklistEvidencePolicy();
    ChecklistEvidenceServiceImpl service = new ChecklistEvidenceServiceImpl(missions, executions, links, media, results, auth, actor,
            policy, org.mapstruct.factory.Mappers.getMapper(ChecklistEvidenceMapper.class), storage,
            mock(com.ondemandmonitoring.media.service.impl.MediaDerivativeServiceImpl.class),
            mock(com.ondemandmonitoring.order.repository.OrderRepository.class),
            mock(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class),
            mock(ChecklistDeliverySuggestionPolicy.class));
    Mission mission; MissionChecklistExecution execution; MediaAsset asset;
    @BeforeEach void setup() {
        org.springframework.test.util.ReflectionTestUtils.setField(service,"inspectionMutation",mock(com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard.class));
        var order = new Order(); order.setId("o"); mission = new Mission(); mission.setId("m"); mission.setOrder(order); mission.setStatus(MissionStatus.PENDING_REVIEW);
        order.getExecutionPlan().setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED);
        order.getExecutionPlan().setRevision(1);
        var item = new OrderChecklistItem(); item.setId("i"); item.setOrder(order); item.setEvidencePolicyVersion(2); item.setMinimumEvidenceCount(1); item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO);
        execution = new MissionChecklistExecution(); execution.setId("e"); execution.setMissionId("m"); execution.setOrderId("o"); execution.setOrderChecklistItem(item); execution.setVersion(0L);
        execution.setExecutionStatus(ChecklistExecutionStatus.COMPLETED);
        execution.setOrderChecklistItemId(item.getId()); ScopeTestFixture.link(execution, mission);
        asset = new MediaAsset(); asset.setId("a"); asset.setMissionId("m"); asset.setType("IMAGE"); asset.setSourceType("DRONE_CAMERA");
        asset.setMediaStatus(MediaStatus.PENDING_MANAGER_APPROVAL); asset.setValidatedAt(Instant.now());
        when(missions.findByIdForUpdate("m")).thenReturn(Optional.of(mission)); when(executions.findById("e")).thenReturn(Optional.of(execution));
        when(media.findByIdForUpdate("a")).thenReturn(Optional.of(asset));
        when(auth.canAttachChecklistEvidence("m")).thenReturn(true); when(auth.canDetachChecklistEvidence("m")).thenReturn(true);
        when(auth.canViewMission("m")).thenReturn(true);
        when(actor.getCurrentUserId()).thenReturn("actor");
        when(links.saveAndFlush(any())).thenAnswer(call -> { MissionChecklistEvidence link = call.getArgument(0); if(link.getId()==null) link.setId(UUID.randomUUID().toString()); return link; });
    }
    BatchChecklistEvidenceRequest request() { return new BatchChecklistEvidenceRequest("a", List.of(new BatchChecklistEvidenceRequest.Target("e", execution.getVersion())), " note "); }
    MissionChecklistEvidence link() { var link=new MissionChecklistEvidence(); link.setId("link"); link.setMissionId("m"); link.setMissionChecklistExecution(execution); link.setMediaAsset(asset); link.setAttachedAt(Instant.now()); return link; }
    void error(ErrorCode code, Runnable command) { assertEquals(code, assertThrows(ApiException.class, command::run).getErrorCode()); }

    @Test void attachesStableMediaIdentityAndTouchesExecution() {
        var response=service.attach("m", request()); assertEquals("a", response.getFirst().getMediaId()); assertEquals("actor", response.getFirst().getAttachedBy());
        assertEquals("note", response.getFirst().getNote()); verify(executions).saveAndFlush(execution);
    }
    @Test void duplicateIsIdempotentEvenWithOldVersion() {
        when(links.findByMissionIdAndMediaAsset_IdAndDetachedAtIsNull("m", "a")).thenReturn(List.of(link())); execution.setVersion(8L);
        assertEquals("link", service.attach("m",new BatchChecklistEvidenceRequest("a", List.of(new BatchChecklistEvidenceRequest.Target("e", 0L)), null)).getFirst().getEvidenceId()); verify(links,never()).saveAndFlush(any()); verify(executions,never()).saveAndFlush(any());
    }
    @Test void rejectsWrongMediaMission() { asset.setMissionId("other"); error(ErrorCode.ACCESS_DENIED,()->service.attach("m",request())); }
    @Test void rejectsWrongExecutionMission() { execution.setMissionId("other"); error(ErrorCode.CHECKLIST_EXECUTION_PARENT_MISMATCH,()->service.attach("m",request())); }
    @Test void rejectsStaleVersion() { execution.setVersion(1L); error(ErrorCode.CONCURRENT_UPDATE,()->service.attach("m",new BatchChecklistEvidenceRequest("a", List.of(new BatchChecklistEvidenceRequest.Target("e", 0L)), null))); }
    @Test void deniesUnassignedActor() { when(auth.canAttachChecklistEvidence("m")).thenReturn(false); error(ErrorCode.ACCESS_DENIED,()->service.attach("m",request())); }
    @Test void permitsSystemSnapshotsAsChecklistEvidence() {
        asset.setSourceType("SATELLITE_SNAPSHOT");

        assertEquals(1, service.attach("m", request()).size());
        assertTrue(service.ready(execution, List.of(link()), false));
    }
    @Test void permitsManualUploadAsTheFallbackWhenTheDroneCannotUpload() {
        asset.setSourceType("MANUAL_UPLOAD");
        assertEquals(1, service.attach("m", request()).size());
    }
    @Test void rejectsUnknownSources() {
        asset.setSourceType(null);
        error(ErrorCode.EVIDENCE_NOT_ELIGIBLE,()->service.attach("m",request()));
    }
    @Test void rejectsPreValidationLinkAndDoesNotCount() {
        asset.setMediaStatus(MediaStatus.UPLOAD_PENDING); asset.setValidatedAt(null);
        assertThrows(com.ondemandmonitoring.common.exception.ApiException.class, () -> service.attach("m",request()));
        assertFalse(service.ready(execution,List.of(link()),false));
    }
    MissionChecklistExecution secondExecution() {
        var second=new MissionChecklistExecution(); second.setId("e2"); second.setMissionId("m"); second.setOrderId("o"); second.setOrderChecklistItem(execution.getOrderChecklistItem()); second.setVersion(0L);
        var secondItem=new OrderChecklistItem(); secondItem.setId("i2"); secondItem.setOrder(mission.getOrder());
        secondItem.setEvidencePolicyVersion(2); secondItem.setMinimumEvidenceCount(1); secondItem.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO);
        second.setOrderChecklistItem(secondItem); second.setOrderChecklistItemId(secondItem.getId()); ScopeTestFixture.link(second, mission);
        when(executions.findById("e2")).thenReturn(Optional.of(second));
        return second;
    }

    @Test void rejectsMultipleTargetsAndConflictingOwner() {
        var second = secondExecution();
        error(ErrorCode.INVALID_REQUEST, () -> service.attach("m", new BatchChecklistEvidenceRequest("a",
                List.of(new BatchChecklistEvidenceRequest.Target("e", 0L), new BatchChecklistEvidenceRequest.Target("e2", 0L)), null)));
        var other = link();
        other.setMissionChecklistExecution(second);
        when(links.findByMissionIdAndMediaAsset_IdAndDetachedAtIsNull("m", "a")).thenReturn(List.of(other));
        error(ErrorCode.EVIDENCE_ALREADY_ATTACHED, () -> service.attach("m", request()));
        verify(links, never()).saveAndFlush(any());
    }

    @Test void grandfatheredSharedMediaAllowsExistingAttachButBlocksTransfer() {
        var second = secondExecution();
        var firstLink = link();
        var secondLink = link();
        secondLink.setId("second-link");
        secondLink.setMissionChecklistExecution(second);
        when(links.findByMissionIdAndMediaAsset_IdAndDetachedAtIsNull("m", "a")).thenReturn(List.of(secondLink, firstLink));
        assertEquals(firstLink.getId(), service.attach("m", request()).getFirst().getEvidenceId());
        error(ErrorCode.EVIDENCE_ALREADY_ATTACHED, () -> service.transfer("m",
                new TransferChecklistEvidenceRequest("a", "e", "e2", 0L, 0L)));
        verify(links, never()).saveAndFlush(any());
    }

    @Test void transferFlushesHistoricalDetachBeforeNewUnselectedLinkAndInvalidatesBothAssessments() {
        var second = secondExecution();
        var old = link();
        old.setSelectedForCustomer(true);
        when(links.findByMissionIdAndMediaAsset_IdAndDetachedAtIsNull("m", "a")).thenReturn(List.of(old));
        var cleanup = mock(com.ondemandmonitoring.media.service.IMediaOrphanCleanupService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "orphanCleanup", cleanup);
        execution.setAssessmentStatus(ChecklistAssessmentStatus.COMPLIANT);
        second.setAssessmentStatus(ChecklistAssessmentStatus.COMPLIANT);
        service.transfer("m", new TransferChecklistEvidenceRequest("a","e","e2",0L,0L));
        var saved = org.mockito.ArgumentCaptor.forClass(MissionChecklistEvidence.class);
        verify(links, times(2)).saveAndFlush(saved.capture());
        assertSame(old, saved.getAllValues().getFirst());
        assertNotNull(old.getDetachedAt());
        assertEquals("actor", old.getDetachedBy());
        var attached = saved.getValue();
        assertNotSame(old, attached);
        assertSame(second, attached.getMissionChecklistExecution());
        assertSame(asset, attached.getMediaAsset());
        assertFalse(attached.isSelectedForCustomer());
        for (var changed : List.of(execution, second)) {
            verify(executions).saveAndFlush(changed);
            assertEquals(ChecklistAssessmentStatus.NOT_ASSESSED, changed.getAssessmentStatus());
        }
        verifyNoInteractions(cleanup, storage);
    }

    @org.junit.jupiter.params.provider.ValueSource(strings = {"sourceVersion","targetVersion","attach","detach","sourceGuard","targetGuard","wrongType","missingLink","sameExecution"})
    @ParameterizedTest void transferValidatesBothSidesBeforeWriting(String failure) {
        var second = secondExecution();
        var request = new TransferChecklistEvidenceRequest("a","e",failure.equals("sameExecution") ? "e" : "e2",0L,0L);
        var guard = (com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard)
                org.springframework.test.util.ReflectionTestUtils.getField(service, "inspectionMutation");
        var expected = switch (failure) {
            case "sourceVersion" -> { execution.setVersion(1L); yield ErrorCode.CONCURRENT_UPDATE; }
            case "targetVersion" -> { second.setVersion(1L); yield ErrorCode.CONCURRENT_UPDATE; }
            case "attach" -> { when(auth.canAttachChecklistEvidence("m")).thenReturn(false); yield ErrorCode.ACCESS_DENIED; }
            case "detach" -> { when(auth.canDetachChecklistEvidence("m")).thenReturn(false); yield ErrorCode.ACCESS_DENIED; }
            case "sourceGuard", "targetGuard" -> {
                doThrow(new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED)).when(guard)
                        .requireDossierEditable("m", failure.equals("sourceGuard") ? "e" : "e2");
                yield ErrorCode.CHECKLIST_EXECUTION_LOCKED;
            }
            case "wrongType" -> { second.getOrderChecklistItem().setRequiredEvidenceType(RequiredEvidenceType.VIDEO); yield ErrorCode.EVIDENCE_NOT_ELIGIBLE; }
            case "sameExecution" -> ErrorCode.INVALID_REQUEST;
            default -> ErrorCode.EVIDENCE_NOT_FOUND;
        };
        error(expected, () -> service.transfer("m", request));
        verify(links, never()).saveAndFlush(any());
        verify(executions, never()).saveAndFlush(any());
    }
    @Test void softDetachPreservesHistoryAndReattachCreatesNewRow() {
        var cleanup=mock(com.ondemandmonitoring.media.service.IMediaOrphanCleanupService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"orphanCleanup",cleanup);
        var old=link(); when(links.findById("link")).thenReturn(Optional.of(old)); service.detach("m","e","link",0L," replace ");
        assertNotNull(old.getDetachedAt()); assertEquals("actor",old.getDetachedBy()); assertEquals("replace",old.getDetachReason()); verify(links,never()).delete(any());
        verify(cleanup).request("a");
        assertNotEquals("link",service.attach("m",request()).getFirst().getEvidenceId());
        verify(cleanup).cancel("a");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"mission", "execution"})
    void siblingEvidenceCannotBeDetachedThroughAnotherScope(String mismatch) {
        var foreign = link();
        if (mismatch.equals("mission")) foreign.setMissionId("sibling");
        else {
            var other = new MissionChecklistExecution(); other.setId("sibling-execution");
            foreign.setMissionChecklistExecution(other);
        }
        when(links.findById("link")).thenReturn(Optional.of(foreign));
        error(ErrorCode.ACCESS_DENIED, () -> service.detach("m", "e", "link", 0L, "wrong scope"));
        assertNull(foreign.getDetachedAt()); assertNull(foreign.getDetachedBy());
        verify(links, never()).saveAndFlush(any()); verify(executions, never()).saveAndFlush(any());
    }
    @Test void pendingAndApprovedLockWhileRejectedReopens() {
        var result=new MissionResult(); when(results.findByMissionId("m")).thenReturn(Optional.of(result));
        for(var state:List.of(MissionResultApprovalStatus.PENDING_MANAGER_APPROVAL,MissionResultApprovalStatus.APPROVED)) { result.setApprovalStatus(state); error(ErrorCode.CHECKLIST_EXECUTION_LOCKED,()->service.attach("m",request())); }
        result.setApprovalStatus(MissionResultApprovalStatus.REJECTED); assertEquals(1,service.attach("m",request()).size());
    }
    @Test void validatedPendingMediaIsOperationallyReadyButRequiresApprovalForFinalReview() {
        assertFalse(service.ready(execution,List.of(),false)); assertTrue(service.ready(execution,List.of(link()),false)); assertFalse(service.ready(execution,List.of(link()),true));
        asset.setMediaStatus(MediaStatus.AVAILABLE); assertTrue(service.ready(execution,List.of(link()),true));
        asset.setMediaStatus(MediaStatus.REJECTED); assertFalse(service.ready(execution,List.of(link()),false));
    }
    @ParameterizedTest @EnumSource(value=MediaStatus.class,names={"UPLOAD_PENDING","UPLOADING","VALIDATING","RETRY_REQUIRED","MANUAL_UPLOAD_REQUIRED","REJECTED"})
    void ineligibleStatesNeverCount(MediaStatus status) { asset.setMediaStatus(status); assertFalse(service.ready(execution,List.of(link()),false)); }
    @Test void configuredImageMinimumCountsDistinctImagesAndRejectsVideos() {
        var item = execution.getOrderChecklistItem();
        item.setEvidencePolicyVersion(2); item.setMinimumEvidenceCount(2); item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE);
        var image = link();
        assertFalse(service.ready(execution, List.of(image), false));
        var second = new MediaAsset(); second.setId("image-2"); second.setMissionId("m"); second.setType("IMAGE");
        second.setSourceType("DRONE_CAMERA"); second.setMediaStatus(MediaStatus.AVAILABLE); second.setValidatedAt(Instant.now());
        var secondLink = new MissionChecklistEvidence(); secondLink.setMissionId("m"); secondLink.setMissionChecklistExecution(execution); secondLink.setMediaAsset(second);
        assertTrue(service.ready(execution, List.of(image, secondLink), false));
        asset.setType("VIDEO");
        assertFalse(service.ready(execution, List.of(image, secondLink), false));
    }

    @Test void configuredVideoRequiresVideoAndImageOrVideoCountsBothKinds() {
        var item = execution.getOrderChecklistItem(); item.setEvidencePolicyVersion(2); item.setMinimumEvidenceCount(1);
        item.setRequiredEvidenceType(RequiredEvidenceType.VIDEO);
        assertFalse(service.ready(execution, List.of(link()), false));
        asset.setType("VIDEO");
        assertTrue(service.ready(execution, List.of(link()), false));
        item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO); item.setMinimumEvidenceCount(2);
        var second = new MediaAsset(); second.setId("image-2"); second.setMissionId("m"); second.setType("IMAGE");
        second.setSourceType("DRONE_CAMERA"); second.setMediaStatus(MediaStatus.AVAILABLE); second.setValidatedAt(Instant.now());
        var secondLink = new MissionChecklistEvidence(); secondLink.setMissionId("m"); secondLink.setMissionChecklistExecution(execution); secondLink.setMediaAsset(second);
        assertTrue(service.ready(execution, List.of(link(), secondLink), false));
    }

    @Test void invalidVersionTwoPolicyFailsClosedAndLegacyV0NeedsNoEvidence() {
        var item = execution.getOrderChecklistItem(); item.setEvidencePolicyVersion(2); item.setMinimumEvidenceCount(51);
        item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO);
        assertFalse(service.ready(execution, List.of(), false));
        execution.setExecutionStatus(ChecklistExecutionStatus.COMPLETED); item.setEvidencePolicyVersion(0);
        item.setMinimumEvidenceCount(0); item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO);
        assertTrue(service.ready(execution, List.of(), true));
    }

    @Test void readinessFailureIdentifiesSnapshotRequirementCountAndWrongType() {
        var item = execution.getOrderChecklistItem(); item.setEvidencePolicyVersion(2); item.setMinimumEvidenceCount(2);
        item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE);
        asset.setType("VIDEO");
        String message = service.readinessFailure(execution, List.of(link()), false);
        assertTrue(message.contains("Check item") || message.contains("requires at least 2 IMAGE"));
        assertTrue(message.contains("current eligible count is 0"));
        assertTrue(message.contains("EVIDENCE_TYPE_NOT_ELIGIBLE"));
    }

    @Test void validUnableToVerifyReasonRemainsEvidenceExceptionForV2() {
        execution.setExecutionStatus(ChecklistExecutionStatus.UNABLE_TO_VERIFY);
        execution.setUnableToVerifyReason("Weather obstruction");
        execution.getOrderChecklistItem().setEvidencePolicyVersion(2);
        execution.getOrderChecklistItem().setMinimumEvidenceCount(3);
        execution.getOrderChecklistItem().setRequiredEvidenceType(RequiredEvidenceType.VIDEO);
        assertTrue(service.ready(execution, List.of(), true));
        execution.setUnableToVerifyReason(" ");
        assertFalse(service.ready(execution, List.of(), false));
    }

    @Test void sameMediaCannotInflateCount() {
        var item = execution.getOrderChecklistItem(); item.setEvidencePolicyVersion(2); item.setMinimumEvidenceCount(2);
        item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO);
        var one = link(); var duplicate = link();
        assertFalse(service.ready(execution, List.of(one, duplicate), false));

    }

    @Test void countsPolicyOneAsLegacyImageOrVideoAndRejectsNullUnsupportedType() {
        var item = execution.getOrderChecklistItem(); item.setEvidencePolicyVersion(1); item.setMinimumEvidenceCount(1);
        item.setRequiredEvidenceType(null);
        asset.setType("VIDEO"); assertTrue(service.ready(execution, List.of(link()), false));
        item.setEvidencePolicyVersion(2); item.setRequiredEvidenceType(null);
        assertFalse(service.ready(execution, List.of(link()), false));
    }

    @Test void unableReasonAndLegacyPolicyAreCompatible() {
        execution.setExecutionStatus(ChecklistExecutionStatus.UNABLE_TO_VERIFY); execution.setUnableToVerifyReason("Weather"); assertTrue(service.ready(execution,List.of(),true));
        execution.setUnableToVerifyReason(" "); assertFalse(service.ready(execution,List.of(),false));
        execution.setExecutionStatus(ChecklistExecutionStatus.COMPLETED); execution.getOrderChecklistItem().setEvidencePolicyVersion(0); execution.getOrderChecklistItem().setMinimumEvidenceCount(0); execution.getOrderChecklistItem().setRequiredEvidenceType(RequiredEvidenceType.IMAGE_OR_VIDEO);
        assertTrue(service.ready(execution,List.of(),true));
    }
    @Test void nonCompliantNotAssessedAndVideoRemainValid() {
        asset.setType("VIDEO"); execution.setAssessmentStatus(ChecklistAssessmentStatus.NON_COMPLIANT); assertTrue(service.ready(execution,List.of(link()),false));
        execution.setAssessmentStatus(ChecklistAssessmentStatus.NOT_ASSESSED); assertTrue(service.ready(execution,List.of(link()),false));
    }
    @Test void distinctMultipleMediaAndDetachedLinks() {
        var one=link(); var two=link(); assertTrue(service.ready(execution,List.of(one,two),false)); one.setDetachedAt(Instant.now()); two.setDetachedAt(Instant.now());
        assertFalse(service.ready(execution,List.of(one,two),false));
    }
    @Test void technicalValidationRequiredEvenWhenAvailable() { asset.setMediaStatus(MediaStatus.AVAILABLE); asset.setValidatedAt(null); assertFalse(service.ready(execution,List.of(link()),true)); }

    @Test void nonCompliantAndUnassessedChecklistsCannotSelectCustomerEvidenceViaApi() {
        var orders=(com.ondemandmonitoring.order.repository.OrderRepository)org.springframework.test.util.ReflectionTestUtils.getField(service,"orders");
        when(missions.findOrderIdByMissionId("m")).thenReturn(Optional.of("o"));
        when(orders.findByIdForUpdate("o")).thenReturn(Optional.of(mission.getOrder()));
        when(executions.findByIdForUpdate("e")).thenReturn(Optional.of(execution));
        when(auth.canSelectCustomerEvidence("m")).thenReturn(true);
        for(var status:List.of(ChecklistAssessmentStatus.NON_COMPLIANT,ChecklistAssessmentStatus.NOT_ASSESSED)){
            execution.setAssessmentStatus(status);
            var failure=assertThrows(ApiException.class,()->service.selectForCustomer("m","e",new com.ondemandmonitoring.mission.dto.request.ChecklistCustomerSelectionRequest(0L,List.of(),false)));
            assertEquals(ErrorCode.CHECKLIST_NOT_READY,failure.getErrorCode());
        }
        verify(links,never()).saveAllAndFlush(any());
    }
}
