package com.ondemandmonitoring.mission.service;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.repository.MediaAssetRepository;
import com.ondemandmonitoring.media.service.IMediaAssetService;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.dto.request.MissionResultRequest;
import com.ondemandmonitoring.delivery.service.IDeliveryWorkflowService;
import com.ondemandmonitoring.mission.service.impl.EvidenceHandoffPolicy;
import com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionPolicy;
import static org.springframework.test.util.ReflectionTestUtils.setField;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.mapper.MissionResultMapper;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.impl.MissionResultService;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.enums.*;
import com.ondemandmonitoring.order.service.IOrderExecutionCompletionPolicy;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MissionResultAggregateApprovalTest {
    MissionResultRepository results = mock(MissionResultRepository.class);
    MissionRepository missions = mock(MissionRepository.class);
    MediaAssetRepository media = mock(MediaAssetRepository.class);
    MissionResultMapper mapper = mock(MissionResultMapper.class);
    IMissionChecklistExecutionService checklist = mock(IMissionChecklistExecutionService.class);
    IOrderExecutionCompletionPolicy completion = mock(IOrderExecutionCompletionPolicy.class);
    AuthenticatedUserResolver user = mock(AuthenticatedUserResolver.class);
    IMissionAuthorizationService auth = mock(IMissionAuthorizationService.class);
    EvidenceHandoffPolicy handoff = mock(EvidenceHandoffPolicy.class);
    InspectionCorrectionPolicy corrections = mock(InspectionCorrectionPolicy.class);
    IDeliveryWorkflowService delivery = mock(IDeliveryWorkflowService.class);
    MissionResultService service = new MissionResultService(results, missions, media, mock(IMediaAssetService.class),
            mapper, completion, checklist, user, auth);
    Order order; Mission mission; MissionResult result; IOrderExecutionCompletionPolicy.LockedExecution aggregate;

    @BeforeEach void setup() {
        setField(service, "inspectionCorrections", corrections);
        setField(service, "evidenceHandoff", handoff);
        setField(service, "deliveryWorkflow", delivery);
        order = new Order(); order.setId("o"); order.setOrderStatus(OrderStatus.APPROVED);
        order.getExecutionPlan().setStatus(ExecutionPlanStatus.FINALIZED); order.getExecutionPlan().setRevision(4);
        mission = new Mission(); mission.setId("m"); mission.setOrder(order); mission.setStatus(MissionStatus.IN_PROGRESS);
        mission.setActualEndAt(java.time.Instant.now());
        mission.setCompletedAt(mission.getActualEndAt());
        result = new MissionResult(); result.setId("r"); result.setMission(mission); result.setStatus(MissionResultStatus.COMPLETED);
        result.setApprovalStatus(MissionResultApprovalStatus.DRAFT);
        var sibling = new Mission();
        sibling.setId("second");
        sibling.setOrder(order);
        sibling.setStatus(MissionStatus.IN_PROGRESS);
        aggregate = new IOrderExecutionCompletionPolicy.LockedExecution(order, List.of(sibling, mission));
        when(missions.findOrderIdByMissionId("m")).thenReturn(Optional.of("o"));
        when(completion.lockAggregate("o")).thenReturn(aggregate);
        when(results.findByMissionId("m")).thenReturn(Optional.of(result));
        when(results.saveAndFlush(result)).thenReturn(result);
        when(auth.canSubmitMissionResult("m")).thenReturn(true);
        when(user.getCurrentUserId()).thenReturn("inspector");
    }

    @Test void confirmationLocksOrderBeforeReviewAndPublishesAfterReevaluation() {
        var request = new MissionResultRequest();
        request.setReviewedBy("spoofed");
        service.upsert("m", request);
        var sequence = inOrder(missions, completion, checklist, handoff, corrections, results, delivery);
        sequence.verify(missions).findOrderIdByMissionId("m");
        sequence.verify(completion).lockAggregate("o");
        sequence.verify(checklist).requireMaterialized(mission);
        sequence.verify(results).findByMissionId("m");
        sequence.verify(handoff).requireReviewable("m");
        sequence.verify(corrections).requireResolved("m");
        sequence.verify(checklist).requireReadyForInspectorApproval(mission);
        sequence.verify(missions).saveAndFlush(mission);
        sequence.verify(results).saveAndFlush(result);
        sequence.verify(completion).completeIfReady(aggregate);
        sequence.verify(delivery).publishInspectedResults("o");
        assertEquals(MissionResultApprovalStatus.APPROVED, result.getApprovalStatus());
        assertEquals("inspector", result.getReviewedBy());
        assertTrue(result.isInspectorConfirmed());
        assertEquals(MissionStatus.COMPLETED, mission.getStatus());
        assertEquals(MissionStatus.IN_PROGRESS, aggregate.missions().getFirst().getStatus());
    }

    @Test void approvedReplayRetriesPublicationWithoutOverwritingAudit() {
        mission.setStatus(MissionStatus.COMPLETED);
        result.setApprovalStatus(MissionResultApprovalStatus.APPROVED);
        result.setReviewedBy("original-inspector");
        result.setNotes("Original report");
        var approvedAt = java.time.Instant.now();
        result.setApprovedAt(approvedAt);
        var request = new MissionResultRequest();
        request.setNotes("Changed");
        service.upsert("m", request);
        assertEquals(approvedAt, result.getApprovedAt());
        assertEquals("original-inspector", result.getReviewedBy());
        assertEquals("Original report", result.getNotes());
        verify(results, never()).saveAndFlush(any());
        verify(missions, never()).saveAndFlush(any());
        verify(completion, never()).completeIfReady(any());
        verify(delivery).publishInspectedResults("o");
    }

    @Test void retiredManagerRouteCannotApprove() {
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(ApiException.class,
                () -> service.approve("r", null)).getErrorCode());
        verifyNoInteractions(results, completion, delivery);
    }

    @Test void readinessFailurePreventsApproval() {
        doThrow(new ApiException(ErrorCode.CHECKLIST_NOT_READY)).when(checklist).requireReadyForInspectorApproval(mission);
        assertBlocked(ErrorCode.CHECKLIST_NOT_READY);
    }

    @Test void queryMappingDoesNotReplaceManagedResultMediaCollection() {
        var original = result.getMediaFiles();
        service.getByMissionId("m");
        assertSame(original, result.getMediaFiles());
        verifyNoInteractions(completion, delivery);
        verify(results, never()).saveAndFlush(any());
    }

    @Test void notesCannotOverrideSelectedMediaShortfall() {
        doThrow(new ApiException(ErrorCode.ORDER_MEDIA_QUANTITY_NOT_MET))
                .when(checklist).requireReadyForInspectorApproval(mission);
        assertBlocked(ErrorCode.ORDER_MEDIA_QUANTITY_NOT_MET);
    }

    @Test void missingPostflightAcceptancePreventsConfirmation() {
        mission.setCompletedAt(null);
        assertBlocked(ErrorCode.MISSION_STATUS_INVALID);
        verifyNoInteractions(handoff);
    }

    @Test void unresolvedCorrectionsPreventConfirmation() {
        doThrow(new ApiException(ErrorCode.CHECKLIST_NOT_READY)).when(corrections).requireResolved("m");
        assertBlocked(ErrorCode.CHECKLIST_NOT_READY);
        verify(checklist, never()).requireReadyForInspectorApproval(any());
    }

    @Test void unauthorizedInspectorCannotEvenReplayAnApprovedResult() {
        result.setApprovalStatus(MissionResultApprovalStatus.APPROVED);
        when(auth.canSubmitMissionResult("m")).thenReturn(false);
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(ApiException.class,
                () -> service.upsert("m", new MissionResultRequest())).getErrorCode());
        verifyNoInteractions(results, delivery);
    }

    private void assertBlocked(ErrorCode expected) {
        var request = new MissionResultRequest();
        request.setNotes("Customer agrees to fewer files");
        assertEquals(expected, assertThrows(ApiException.class, () -> service.upsert("m", request)).getErrorCode());
        assertEquals(MissionResultApprovalStatus.DRAFT, result.getApprovalStatus());
        assertEquals(MissionStatus.IN_PROGRESS, mission.getStatus());
        verify(completion, never()).completeIfReady(any());
        verify(results, never()).saveAndFlush(any());
        verify(missions, never()).saveAndFlush(any());
        verifyNoInteractions(delivery);
    }
}
