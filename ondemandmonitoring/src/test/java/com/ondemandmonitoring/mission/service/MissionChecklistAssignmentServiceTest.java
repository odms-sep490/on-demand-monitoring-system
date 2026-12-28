package com.ondemandmonitoring.mission.service;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.dto.request.ChecklistAssignmentSelectionRequest;
import com.ondemandmonitoring.mission.mapper.MissionChecklistAssignmentMapper;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.impl.MissionChecklistAssignmentServiceImpl;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.ExecutionPlanStatus;
import com.ondemandmonitoring.order.repository.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MissionChecklistAssignmentServiceTest {
    OrderRepository orders=mock(OrderRepository.class);
    MissionRepository missions=mock(MissionRepository.class);
    OrderChecklistItemRepository items=mock(OrderChecklistItemRepository.class);
    MissionChecklistAssignmentRepository assignments=mock(MissionChecklistAssignmentRepository.class);
    MissionChecklistExecutionRepository executions=mock(MissionChecklistExecutionRepository.class);
    AuthenticatedUserResolver actor=mock(AuthenticatedUserResolver.class);
    com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService acceptedGuidance=mock(com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService.class);
    MissionChecklistAssignmentServiceImpl service=new MissionChecklistAssignmentServiceImpl(orders,missions,items,assignments,executions,actor,
            org.mapstruct.factory.Mappers.getMapper(MissionChecklistAssignmentMapper.class),acceptedGuidance);
    Order order; Mission mission; OrderChecklistItem item;
    @BeforeEach void setup() {
        order=new Order(); order.setId("o"); order.getExecutionPlan().setRevision(2);
        mission=new Mission(); mission.setId("m"); mission.setOrder(order);
        mission.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.PLANNING);
        item=new OrderChecklistItem(); item.setId("i"); item.setOrder(order); item.setContent("Snapshot");
        when(missions.findById("m")).thenReturn(Optional.of(mission));
        when(missions.findOrderIdByMissionId("m")).thenReturn(Optional.of("o"));
        when(orders.findByIdForUpdate("o")).thenReturn(Optional.of(order)); when(items.findById("i")).thenReturn(Optional.of(item));
        when(actor.getCurrentUserId()).thenReturn("manager");
    }
    ChecklistAssignmentSelectionRequest request(String... ids) {
        return new ChecklistAssignmentSelectionRequest(2L,Arrays.stream(ids).map(ChecklistAssignmentSelectionRequest.Item::new).toList());
    }
    void error(ErrorCode code,Runnable action) { assertEquals(code,assertThrows(ApiException.class,action::run).getErrorCode()); verify(assignments,never()).saveAllAndFlush(any()); }
    @Test void loadsOrderAndMissionAndIncrementsPublicRevisionWithoutExecutions() {
        var result=service.replace("m",request("i")); var sequence=inOrder(orders,missions);
        sequence.verify(missions).findOrderIdByMissionId("m"); sequence.verify(orders).findByIdForUpdate("o"); sequence.verify(missions).findById("m");
        assertEquals(3,result.revision()); verify(executions,never()).saveAllAndFlush(any());
        verify(assignments).saveAllAndFlush(argThat(rows->rows.iterator().hasNext() && rows.iterator().next().getDisplayOrder()==0));
    }
    @Test void excludedCommercialRequestsCannotBeAssignedViaApi() {
        for (var status : List.of(com.ondemandmonitoring.order.enums.ChecklistReviewStatus.DUPLICATE,
                com.ondemandmonitoring.order.enums.ChecklistReviewStatus.REJECTED)) {
            item.setReviewStatus(status);
            error(ErrorCode.ORDER_CHECKLIST_REVIEW_INVALID, () -> service.replace("m", request("i")));
        }
        verify(assignments, never()).saveAllAndFlush(any());
    }
    @Test void duplicateSelectionRejectedBeforeDiff() { error(ErrorCode.CHECKLIST_ASSIGNMENT_DUPLICATE,()->service.replace("m",request("i","i"))); }
    @Test void acceptedSnapshotMissingCustomItemRejectsSelectionBeforeDiff() {
        item.setSourceType(com.ondemandmonitoring.order.enums.OrderChecklistSourceType.CUSTOMER_CUSTOM);
        item.setCustomGuidance(new com.ondemandmonitoring.order.domain.ChecklistGuidanceContent("Draft", List.of(), List.of(), List.of()));
        when(acceptedGuidance.findForOrder("o")).thenReturn(new com.ondemandmonitoring.finance.dto.ChecklistGuidanceSnapshot(1,List.of()));
        error(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID,()->service.replace("m",request("i")));
        verify(orders,never()).saveAndFlush(any());
        verify(items,never()).saveAll(any());
    }
    @Test void legacyAcceptedQuoteAllowsCustomSelection() {
        item.setSourceType(com.ondemandmonitoring.order.enums.OrderChecklistSourceType.CUSTOMER_CUSTOM);
        assertEquals(3,service.replace("m",request("i")).revision());
        verify(acceptedGuidance,times(1)).findForOrder("o");
    }
    @Test void acceptedCustomSnapshotAllowsSelectionEvenWhenDraftVersionDiffers() {
        item.setSourceType(com.ondemandmonitoring.order.enums.OrderChecklistSourceType.CUSTOMER_CUSTOM);
        item.setGuidanceVersion(99);
        when(acceptedGuidance.findForOrder("o")).thenReturn(new com.ondemandmonitoring.finance.dto.ChecklistGuidanceSnapshot(1,List.of(
                new com.ondemandmonitoring.finance.dto.ChecklistGuidanceSnapshot.Item("i",1,2,"Accepted",List.of("Step"),List.of("Input"),List.of("Output")))));
        assertEquals(3,service.replace("m",request("i")).revision());
        verify(acceptedGuidance,times(1)).findForOrder("o");
    }
    @Test void staleRevisionRejectedBeforeDiff() { order.getExecutionPlan().setRevision(3); error(ErrorCode.EXECUTION_PLAN_REVISION_CONFLICT,()->service.replace("m",request("i"))); }
    @Test void crossOrderSelectionRejectedBeforeDiff() {
        var foreign=new Order(); foreign.setId("other"); item.setOrder(foreign);
        error(ErrorCode.CHECKLIST_ASSIGNMENT_CROSS_ORDER,()->service.replace("m",request("i")));
    }
    @Test void finalizedOrderAllowsUnconfirmedMissionSelectionAndAdvancesRevision() {
        order.getExecutionPlan().setStatus(ExecutionPlanStatus.FINALIZED);
        assertEquals(3, service.replace("m", request("i")).revision());
        verify(executions, never()).saveAllAndFlush(any());
    }
    @Test void confirmedMissionCannotRewriteSelection() {
        order.getExecutionPlan().setStatus(ExecutionPlanStatus.FINALIZED);
        mission.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.READY);
        error(ErrorCode.EXECUTION_PLAN_NOT_DRAFT, () -> service.replace("m", request("i")));
    }
    @Test void materializedMissionCannotRewriteSelectionEvenInDraft() {
        when(executions.findOrderedByMissionId("m")).thenReturn(List.of(new MissionChecklistExecution()));
        error(ErrorCode.MISSION_PLANNING_ONLY, () -> service.replace("m", request("i")));
    }
    @Test void removingSelectionIsAuditedNotDeleted() {
        var a=new MissionChecklistAssignment(); a.setId("a"); a.setMissionId("m"); a.setOrderId("o"); a.setOrderChecklistItemId("i"); a.setOrderChecklistItem(item);
        when(assignments.findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc("m")).thenReturn(List.of(a));
        service.replace("m",request()); assertEquals("manager",a.getRemovedBy()); assertNotNull(a.getRemovedAt());
        verify(assignments,never()).delete(any()); assertEquals(3,order.getExecutionPlan().getRevision());
    }
    @org.springframework.context.annotation.Configuration
    @org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
    static class MethodSecurityConfig {}

    @Test void assignedStaffCanInitializeOnlyItsNewInternalDraftThroughMethodSecurity() {
        var authorization = mock(IMissionAuthorizationService.class);
        when(authorization.canRequestInspectionCorrection("source")).thenReturn(true);
        var source = new Mission(); source.setId("source"); source.setOrder(order);
        var correction = new com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection();
        correction.setId("correction"); correction.setMission(source); correction.setSupplementalMission(mission);
        correction.setStatus(com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus.OPEN);
        mission.setInspectionCorrection(correction);
        mission.setPurpose(com.ondemandmonitoring.mission.enums.MissionPurpose.REWORK);
        var execution = new MissionChecklistExecution(); execution.setOrderChecklistItemId("i");
        var correctionItem = new com.ondemandmonitoring.mission.inspection.domain.InspectionCorrectionItem();
        correctionItem.setExecution(execution);
        var correctionItems = mock(com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionItemRepository.class);
        when(correctionItems.findItems("correction")).thenReturn(List.of(correctionItem));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"inspectionItems",correctionItems);
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.register(MethodSecurityConfig.class);
        context.registerBean("missionAuthorizationService", IMissionAuthorizationService.class, () -> authorization);
        context.registerBean("inspectionItems", com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionItemRepository.class, () -> correctionItems);
        context.registerBean("revisionCaseItems", com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository.class, () -> mock(com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository.class));
        context.registerBean("acceptedGuidance", com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService.class, () -> acceptedGuidance);
        context.registerBean("assignmentService", IMissionChecklistAssignmentService.class, () -> service);
        context.refresh();
        var secured = context.getBean(IMissionChecklistAssignmentService.class);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("staff", "n/a",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_STAFF"))));
        try {
            assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> secured.replace("m",request("i")));
            assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> secured.initializeInternalCorrectionDraft("unrelated","m",request("i")));
            assertEquals(3, secured.initializeInternalCorrectionDraft("source","m",request("i")).revision());
            when(assignments.findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc("m")).thenReturn(List.of(new MissionChecklistAssignment()));
            assertEquals(ErrorCode.MISSION_PLANNING_ONLY, assertThrows(ApiException.class,
                () -> secured.initializeInternalCorrectionDraft("source","m",request("i"))).getErrorCode());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext(); context.close();
        }
    }

}
