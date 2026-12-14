package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.dto.request.ChecklistAssignmentSelectionRequest;
import com.ondemandmonitoring.mission.dto.response.ChecklistAssignmentSelectionResponse;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.mapper.MissionChecklistAssignmentMapper;
import com.ondemandmonitoring.mission.mapper.MissionChecklistGuidanceContext;
import com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.IMissionChecklistAssignmentService;
import com.ondemandmonitoring.order.enums.ChecklistAssignmentStatus;
import com.ondemandmonitoring.order.enums.ExecutionPlanStatus;
import com.ondemandmonitoring.order.repository.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MissionChecklistAssignmentServiceImpl implements IMissionChecklistAssignmentService {
    private final OrderRepository orders;
    private final MissionRepository missions;
    @org.springframework.beans.factory.annotation.Autowired private com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionItemRepository inspectionItems;
    private final OrderChecklistItemRepository items;
    private final MissionChecklistAssignmentRepository assignments;
    private final MissionChecklistExecutionRepository executions;
    private final AuthenticatedUserResolver currentUser;
    private final MissionChecklistAssignmentMapper mapper;
    private final IAcceptedChecklistGuidanceService acceptedGuidance;
    @Autowired
    private com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository revisionCaseItems;

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public ChecklistAssignmentSelectionResponse get(String missionId) { return response(mission(missionId)); }

    /** Initializes only a fresh internal draft after an authorized source correction decision. */
    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN') or @missionAuthorizationService.canRequestInspectionCorrection(#sourceMissionId) or @missionAuthorizationService.canAttachChecklistEvidence(#sourceMissionId)")
    public ChecklistAssignmentSelectionResponse initializeInternalCorrectionDraft(String sourceMissionId, String missionId,
            ChecklistAssignmentSelectionRequest request) {
        var draft = mission(missionId);
        if (draft.getInspectionCorrection() == null
                || !sourceMissionId.equals(draft.getInspectionCorrection().getMission().getId()))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (!assignments.findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc(missionId).isEmpty())
            throw new ApiException(ErrorCode.MISSION_PLANNING_ONLY);
        return replaceSelection(missionId, request);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public ChecklistAssignmentSelectionResponse replace(String missionId, ChecklistAssignmentSelectionRequest request) {
        return replaceSelection(missionId, request);
    }

    private ChecklistAssignmentSelectionResponse replaceSelection(String missionId, ChecklistAssignmentSelectionRequest request) {
        // Read only the id before locking. Loading the graph here can cache a stale plan revision.
        var orderId = missions.findOrderIdByMissionId(missionId)
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        var order = orders.findByIdForUpdate(orderId).orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var mission = missions.findById(missionId).orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        if (!orderId.equals(mission.getOrder().getId())) throw new ApiException(ErrorCode.CHECKLIST_ASSIGNMENT_CROSS_ORDER);
        boolean finalizedPlanning = order.getExecutionPlan().getStatus() == ExecutionPlanStatus.FINALIZED
                && mission.getStatus() == MissionStatus.PLANNING;
        if (order.getExecutionPlan().getStatus() != ExecutionPlanStatus.DRAFT && !finalizedPlanning)
            throw new ApiException(ErrorCode.EXECUTION_PLAN_NOT_DRAFT);
        if (request == null || request.expectedPlanRevision() == null || request.items() == null)
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        if (order.getExecutionPlan().getRevision() != request.expectedPlanRevision()
                || order.getExecutionPlan().getRevision() == Long.MAX_VALUE)
            throw new ApiException(ErrorCode.EXECUTION_PLAN_REVISION_CONFLICT);
        if (mission.getStatus() != MissionStatus.PLANNING || mission.getCancellationAt() != null
                || !executions.findOrderedByMissionId(missionId).isEmpty())
            throw new ApiException(ErrorCode.MISSION_PLANNING_ONLY);
        var selected = new LinkedHashMap<String, com.ondemandmonitoring.order.domain.OrderChecklistItem>();
        for (var entry : request.items()) {
            if (entry == null || entry.orderChecklistItemId() == null || entry.orderChecklistItemId().isBlank())
                throw new ApiException(ErrorCode.INVALID_REQUEST);
            var item = items.findById(entry.orderChecklistItemId()).orElseThrow(() -> new ApiException(ErrorCode.CHECKLIST_ASSIGNMENT_CROSS_ORDER));
            if (!orderId.equals(item.getOrder().getId())) throw new ApiException(ErrorCode.CHECKLIST_ASSIGNMENT_CROSS_ORDER);
            long effectiveOrderRev = order.getChecklistRevision() == 0 ? 1 : order.getChecklistRevision();
            if (item.getChecklistRevision() != effectiveOrderRev) throw new ApiException(ErrorCode.ORDER_CHECKLIST_REVISION_CONFLICT);
            com.ondemandmonitoring.order.domain.ChecklistReviewPolicy.requireExecutable(item);
            if (selected.put(item.getId(), item) != null) throw new ApiException(ErrorCode.CHECKLIST_ASSIGNMENT_DUPLICATE);
        }
        // One checklist item belongs to at most one effective Mission (cancelled Missions release their items).
        var guidance = new MissionChecklistGuidanceContext(acceptedGuidance.findForOrder(orderId));
        selected.values().forEach(guidance::resolve);
        boolean rework = mission.getPurpose() == com.ondemandmonitoring.mission.enums.MissionPurpose.REWORK;
        if (rework && mission.getInspectionCorrection()!=null) {
            var correction=mission.getInspectionCorrection();
            var allowed=inspectionItems.findItems(correction.getId()).stream().filter(i -> i.getExecution().getAssessmentStatus() != com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus.COMPLIANT).map(i->i.getExecution().getOrderChecklistItemId()).collect(java.util.stream.Collectors.toSet());
            if(correction.getStatus()!=com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus.OPEN
                    || correction.getSupplementalMission()==null || !missionId.equals(correction.getSupplementalMission().getId())
                    || !orderId.equals(correction.getMission().getOrder().getId()) || !allowed.equals(selected.keySet()))
                throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        } else if (rework) {
            if (mission.getResultRevisionCaseId() == null) throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
            var caseItemsForMission = revisionCaseItems.findByResultRevisionCaseIdAndOrderChecklistItemIdInOrderByCreatedAtAsc(
                    mission.getResultRevisionCaseId(), selected.keySet());
            if (caseItemsForMission.size() != selected.size() || caseItemsForMission.stream().anyMatch(item ->
                    item.getScopeDecision() != com.ondemandmonitoring.delivery.enums.ResultRevisionScope.IN_SCOPE
                    || item.getStrategy() != com.ondemandmonitoring.delivery.enums.ResultRevisionStrategy.REWORK
                    || !missionId.equals(item.getAssignedReworkMissionId())))
                throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        }
        var ownerMissions = new HashMap<String, Mission>();
        for (var other : rework ? List.<MissionChecklistAssignment>of() : assignments.findActiveByOrderId(orderId)) {
            if (missionId.equals(other.getMissionId()) || !selected.containsKey(other.getOrderChecklistItemId())) continue;
            var owner = ownerMissions.computeIfAbsent(other.getMissionId(), id -> missions.findById(id)
                    .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND)));
            if (ExecutionPlanCoverageService.effective(owner))
                throw new ApiException(ErrorCode.CHECKLIST_ALREADY_ASSIGNED,
                        "Checklist item " + other.getOrderChecklistItemId() + " is already assigned to Mission "
                                + owner.getMissionCode());
        }
        var active = assignments.findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc(missionId);
        var retained = new HashMap<String, MissionChecklistAssignment>();
        String actor = currentUser.getCurrentUserId();
        Instant now = Instant.now();
        var released = new ArrayList<com.ondemandmonitoring.order.domain.OrderChecklistItem>();
        for (var assignment : active) {
            if (!ChecklistAssignmentIntegrity.matches(mission, assignment)) throw new ApiException(ErrorCode.CHECKLIST_ASSIGNMENT_CROSS_ORDER);
            if (selected.containsKey(assignment.getOrderChecklistItemId())) retained.put(assignment.getOrderChecklistItemId(), assignment);
            else {
                assignment.setRemovedAt(now); assignment.setRemovedBy(actor); assignment.setRemovalReason("Replaced planning selection");
                var item = assignment.getOrderChecklistItem();
                item.setAssignmentStatus(ChecklistAssignmentStatus.UNASSIGNED); released.add(item);
            }
        }
        assignments.saveAllAndFlush(active);
        items.saveAll(released);
        var changed = new ArrayList<MissionChecklistAssignment>();
        int position = 0;
        for (var item : selected.values()) {
            var assignment = retained.get(item.getId());
            if (assignment == null) {
                assignment = new MissionChecklistAssignment();
                assignment.setMissionId(missionId); assignment.setOrderId(orderId); assignment.setOrderChecklistItemId(item.getId());
                assignment.setMission(mission); assignment.setOrderChecklistItem(item);
                assignment.setAssignedAt(now); assignment.setAssignedBy(actor);
            }
            assignment.setDisplayOrder(position++); changed.add(assignment);
            item.setAssignmentStatus(ChecklistAssignmentStatus.ASSIGNED);
        }
        assignments.saveAllAndFlush(changed);
        if (rework) ChecklistAssignmentStatusSync.recompute(mission, selected.values(), assignments.findActiveByOrderId(orderId));
        items.saveAll(selected.values());
        order.getExecutionPlan().setRevision(Math.addExact(order.getExecutionPlan().getRevision(), 1));
        orders.saveAndFlush(order);
        return response(mission);
    }

    private Mission mission(String id) { return missions.findById(id).orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND)); }
    private ChecklistAssignmentSelectionResponse response(Mission mission) {
        return new ChecklistAssignmentSelectionResponse(mission.getId(), mission.getOrder().getExecutionPlan().getRevision(),
                assignments.findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc(mission.getId()).stream().map(mapper::toResponse).toList());
    }
}
