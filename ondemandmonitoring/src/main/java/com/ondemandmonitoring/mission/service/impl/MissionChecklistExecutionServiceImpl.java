package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionChecklistExecution;
import com.ondemandmonitoring.mission.dto.request.ChecklistExecutionUpdateRequest;
import com.ondemandmonitoring.mission.dto.response.ChecklistExecutionResponse;
import com.ondemandmonitoring.mission.dto.response.MissionChecklistResponse;
import com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus;
import com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus;
import com.ondemandmonitoring.mission.enums.MissionResultApprovalStatus;
import com.ondemandmonitoring.mission.mapper.MissionChecklistExecutionMapper;
import com.ondemandmonitoring.mission.mapper.MissionChecklistGuidanceContext;
import com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import com.ondemandmonitoring.mission.service.IMissionChecklistExecutionService;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MissionChecklistExecutionServiceImpl implements IMissionChecklistExecutionService {
    private final MissionRepository missions;
    @org.springframework.beans.factory.annotation.Autowired private com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard inspectionMutation;
    @org.springframework.beans.factory.annotation.Autowired private com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionPolicy inspectionCorrections;
    private final com.ondemandmonitoring.mission.service.IMissionChecklistScopeService scope;
    private final MissionChecklistExecutionRepository executions;
    private final MissionResultRepository results;
    private final IMissionAuthorizationService authorization;
    private final AuthenticatedUserResolver currentUser;
    private final MissionChecklistExecutionMapper mapper;
    private final com.ondemandmonitoring.mission.service.IChecklistEvidenceService evidenceService;
    private final IAcceptedChecklistGuidanceService acceptedGuidance;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ondemandmonitoring.finance.service.impl.ObjectChecklistBridge objectChecklistBridge;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ondemandmonitoring.mission.workspace.MissionWorkspaceEvents> workspaceEvents;

    @Override
    @Transactional(readOnly = true)
    public void requireMaterialized(Mission mission) { scope.requireMaterialized(mission); }

    @Override
    @Transactional
    public void markMissionFailed(String missionId, String reason) {
        Instant now = Instant.now();
        String failureReason = trimmed(reason, 1000);
        if (failureReason == null) failureReason = "Mission failed during flight";
        List<MissionChecklistExecution> missionExecutions = executions.findOrderedByMissionId(missionId);
        for (MissionChecklistExecution execution : missionExecutions) {
            execution.setExecutionStatus(ChecklistExecutionStatus.UNABLE_TO_VERIFY);
            execution.setUnableToVerifyReason(failureReason);
            if (execution.getStartedAt() == null) execution.setStartedAt(now);
            execution.setCompletedAt(now);
            execution.setAssessmentStatus(ChecklistAssessmentStatus.NOT_ASSESSED);
            execution.setAssessmentNote(null);
            execution.setAssessedBy(null);
            execution.setAssessedAt(null);
            execution.setLastModifiedBy(currentUser.getCurrentUserId());
            execution.setUpdatedAt(now);
        }
        executions.saveAll(missionExecutions);
    }

    @Override
    @Transactional(readOnly = true)
    public MissionChecklistResponse getByMissionId(String missionId) {
        Mission mission = requireMission(missionId, false);
        if (!authorization.canViewMission(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        var links = evidenceService.active(missionId);
        var actual = executions.findOrderedByMissionId(missionId);
        var guidance = new MissionChecklistGuidanceContext(acceptedGuidance.findForOrder(mission.getOrder().getId()));
        var bridgeCtx = objectChecklistBridge == null ? null : objectChecklistBridge.syncAndResolve(mission.getOrder(), false);
        boolean customerSelectionEditable = authorization.canSelectCustomerEvidence(missionId);
        var delegated = inspectionCorrections.delegatedExecutions(missionId);
        var rows = actual.stream().map(e -> {
            var response = evidenceService.enrich(mapper.toResponse(e, guidance), e, links);
            if (objectChecklistBridge != null && bridgeCtx != null) {
                objectChecklistBridge.enrichExecution(response, e.getOrderChecklistItem(), bridgeCtx);
            }
            response.setCustomerSelectionEditable(customerSelectionEditable && e.getAssessmentStatus() == ChecklistAssessmentStatus.COMPLIANT && !delegated.containsKey(e.getId()));
            var replacement=delegated.get(e.getId());
            if(replacement!=null) {
                response.setFulfilledByMissionId(replacement.getMissionId());response.setFulfilledByMissionCode(replacement.getMission().getMissionCode());
                response.setEvidenceReady(true);response.setEvidenceRequirementSatisfied(true);response.setReadyForFinalApproval(true);response.setBlockingReasons(List.of());
            }
            return response;
        }).toList();
        boolean operational = scope.isMaterialized(mission) && operationalReady(mission, actual, links);
        var quantity = selectedDeliveryQuantity(actual, links, delegated);
        var evidenceQuantity = MissionEvidenceQuantityPolicy.evaluate(actual, links, delegated, evidenceService::active, false);
        boolean selectionConflict = MissionEvidenceQuantityPolicy.customerSelectionConflict(actual, links, delegated, evidenceService::active)
                || supplementalSelectionConflict(mission, links);
        boolean finalReady = !selectionConflict && quantity.ready() && operational && !inspectionCorrections.hasOpen(missionId) && actual.stream().allMatch(e -> delegated.containsKey(e.getId()) || evidenceService.readyForInspectorApproval(e, links));
        var blockers = new java.util.LinkedHashSet<String>();
        rows.forEach(r -> blockers.addAll(r.getBlockingReasons()));
        if (selectionConflict) blockers.add("CUSTOMER_MEDIA_ALREADY_SELECTED");
        if (!quantity.ready()) blockers.add("DELIVERY_MEDIA_QUANTITY_NOT_MET");
        if (!evidenceQuantity.ready()) blockers.add("EVIDENCE_MEDIA_QUANTITY_NOT_MET");
        if (!operational && blockers.isEmpty()) blockers.add(MissionRuntimeGate.isStructurallyFinalized(mission)
                ? "CHECKLIST_EXECUTION_INTEGRITY_INVALID" : "CHECKLIST_ASSIGNMENT_NOT_FINALIZED");
        // Preserve Phase 5 readyForSubmission as package readiness; actor/status/result locks are independent.
        return new MissionChecklistResponse(missionId, mission.getOrder().getChecklistSnapshotAt() == null,
                operational, rows,
                operational, operational
                        && mission.getStatus() == com.ondemandmonitoring.mission.enums.MissionStatus.IN_PROGRESS
                        && mission.getActualEndAt() != null && mission.getCompletedAt() == null,
                finalReady, List.copyOf(blockers), quantity, evidenceQuantity);
    }

    @Override
    @Transactional
    public ChecklistExecutionResponse update(String missionId, String executionId,
            ChecklistExecutionUpdateRequest request) {
        // All execution mutations and result submissions/reviews lock the same Mission first.
        // This prevents a submit from racing an execution update across different rows.
        Mission mission = requireMission(missionId, true);
        boolean canExecute = authorization.canExecuteMonitoringChecklist(missionId);
        boolean canAssess = authorization.canAssessMonitoringChecklist(missionId);
        if (!canExecute && !canAssess) throw new ApiException(ErrorCode.ACCESS_DENIED);
        var result = results.findByMissionId(missionId);
        boolean rejected = result.map(r -> r.getApprovalStatus() == MissionResultApprovalStatus.REJECTED).orElse(false);
        if (result.map(r -> r.getApprovalStatus() == MissionResultApprovalStatus.PENDING_MANAGER_APPROVAL
                || r.getApprovalStatus() == MissionResultApprovalStatus.APPROVED).orElse(false)) {
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED);
        }
        // Keep the aggregate lock order (Mission, then its execution row) and make
        // the expected-version check observe the latest committed execution state.
        MissionChecklistExecution execution = executions.findByIdForUpdate(executionId)
                .orElseThrow(() -> new ApiException(ErrorCode.CHECKLIST_EXECUTION_NOT_FOUND));
        inspectionMutation.requireEditable(missionId,executionId);
        if (!missionId.equals(execution.getMissionId()))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_PARENT_MISMATCH);
        scope.requireMaterialized(mission);
        if (!ChecklistAssignmentIntegrity.matches(mission, execution))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        requireSameOrder(mission, execution.getOrderChecklistItem());
        var guidance = new MissionChecklistGuidanceContext(acceptedGuidance.findForOrder(mission.getOrder().getId()));
        guidance.resolve(execution.getOrderChecklistItem());
        if (!Objects.equals(execution.getOrderId(), mission.getOrder().getId()))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        if (request == null || request.getExpectedVersion() == null || request.getExpectedVersion() < 0
                || request.getExecutionStatus() == null || request.getAssessmentStatus() == null)
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        if (!request.getExpectedVersion().equals(execution.getVersion()))
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        ChecklistExecutionStatus next = request.getExecutionStatus();
        ChecklistExecutionStatus previous = execution.getExecutionStatus();
        String reason = trimmed(request.getUnableToVerifyReason(), 1000);
        String observation = trimmed(request.getObservation(), 2000);
        // Omitted text preserves its owner's report, including when one account holds both roles.
        // An explicit blank string clears optional text.
        if (request.getObservation() == null) observation = execution.getObservation();
        if (request.getUnableToVerifyReason() == null) reason = execution.getUnableToVerifyReason();
        boolean executionChanged = next != previous
                || !Objects.equals(observation, execution.getObservation())
                || !Objects.equals(next == ChecklistExecutionStatus.UNABLE_TO_VERIFY ? reason : null,
                        execution.getUnableToVerifyReason());
        String assessmentNote = trimmed(request.getAssessmentNote(), 2000);
        // Omission preserves inspector-owned text; reporters cannot clear it with a blank.
        if (request.getAssessmentNote() == null) assessmentNote = execution.getAssessmentNote();
        boolean assessmentChanged = request.getAssessmentStatus() != execution.getAssessmentStatus()
                || !Objects.equals(assessmentNote, execution.getAssessmentNote());
        if (executionChanged) inspectionMutation.requireDossierEditable(missionId, executionId);
        if (executionChanged && !canExecute)
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (assessmentChanged && !canAssess) throw new ApiException(ErrorCode.ACCESS_DENIED);
        boolean requiresStart = mission.getStatus() == com.ondemandmonitoring.mission.enums.MissionStatus.IN_PROGRESS
                && execution.getOrderChecklistItem().getEvidencePolicyVersion() > 0
                && previous == ChecklistExecutionStatus.PENDING && next.isTerminal();
        if (requiresStart || !validTransition(previous, next, rejected))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_TRANSITION_INVALID);
        if (next == ChecklistExecutionStatus.UNABLE_TO_VERIFY && reason == null)
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Unable to verify requires a non-blank reason");
        Instant now = Instant.now();
        Instant startedAt = next == ChecklistExecutionStatus.PENDING
                ? null : execution.getStartedAt() == null ? now : execution.getStartedAt();
        Instant completedAt = next.isTerminal()
                ? (previous == next ? execution.getCompletedAt() : now) : null;
        String unableToVerifyReason = next == ChecklistExecutionStatus.UNABLE_TO_VERIFY ? reason : null;
        if (executionChanged && next == ChecklistExecutionStatus.COMPLETED) {
            var activeEvidence = evidenceService.active(missionId);
            if (!evidenceService.evidenceRequirementsSatisfied(execution, activeEvidence, false)) {
                String failure = evidenceService.readinessFailure(execution, activeEvidence, false);
                throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,
                        failure == null ? "Attach eligible evidence before completing this checklist item." : failure);
            }
        }
        ChecklistAssessmentStatus nextAssessment = request.getAssessmentStatus();
        String assessedBy = assessmentChanged ? currentUser.getCurrentUserId() : execution.getAssessedBy();
        Instant assessedAt = assessmentChanged ? now : execution.getAssessedAt();
        // Staff changes invalidate acceptance. An account with both roles must explicitly change
        // the assessment in this command to reassess; echoing an old COMPLIANT value is insufficient.
        if (executionChanged && !assessmentChanged) {
            nextAssessment = ChecklistAssessmentStatus.NOT_ASSESSED;
            assessmentNote = null;
            assessedBy = null;
            assessedAt = null;
        }
        // A repeated command still records an audit event and consumes its expected version.
        // Keep the managed entity clean until the atomic version compare-and-set runs;
        // otherwise flushAutomatically would increment @Version before the CAS.
        try {
            int updated = executions.updateIfVersionMatches(
                    executionId,
                    request.getExpectedVersion(),
                    next.name(),
                    nextAssessment.name(),
                    observation,
                    unableToVerifyReason,
                    startedAt,
                    completedAt,
                    currentUser.getCurrentUserId(),
                    now,
                    assessmentNote,
                    assessedBy,
                    assessedAt);
            if (updated != 1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
            // Native compare-and-set bypasses Hibernate flush listeners.
            if (workspaceEvents != null) workspaceEvents.ifAvailable(events -> events.changed(missionId,
                    java.util.Set.of("checklist", "permissions", "corrections")));
            MissionChecklistExecution updatedExecution = executions.findById(executionId)
                    .orElseThrow(() -> new ApiException(ErrorCode.CHECKLIST_EXECUTION_NOT_FOUND));
            var currentEvidence = evidenceService.active(missionId);
            if (nextAssessment != ChecklistAssessmentStatus.COMPLIANT) {
                // A failed/reopened assessment invalidates the delivery choice, not its evidence attachments.
                currentEvidence.stream().filter(link -> executionId.equals(link.getMissionChecklistExecution().getId()))
                    .forEach(link -> {
                        link.setSelectedForCustomer(false);
                        link.setSelectedBy(null);
                        link.setSelectedAt(null);
                    });
            }
            var enriched = evidenceService.enrich(mapper.toResponse(updatedExecution, guidance), updatedExecution, currentEvidence);
            if (objectChecklistBridge != null) {
                objectChecklistBridge.enrichExecution(
                        enriched,
                        updatedExecution.getOrderChecklistItem(),
                        objectChecklistBridge.syncAndResolve(mission.getOrder(), false));
            }
            return enriched;
        } catch (org.springframework.dao.DataIntegrityViolationException | org.hibernate.exception.ConstraintViolationException exception) {
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        }
    }

    private boolean validTransition(ChecklistExecutionStatus previous, ChecklistExecutionStatus next, boolean rejected) {
        if (previous == next) return true;
        if (previous.isTerminal()) return rejected;
        if (previous == ChecklistExecutionStatus.PENDING)
            return next == ChecklistExecutionStatus.IN_PROGRESS || next.isTerminal();
        return next.isTerminal();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isReadyForSubmission(Mission mission) {
        if (!scope.isMaterialized(mission)) return false;
        List<MissionChecklistExecution> actual = executions.findOrderedByMissionId(mission.getId());
        var links = evidenceService.active(mission.getId());
        return operationalReady(mission, actual, links);
    }

    private boolean operationalReady(Mission mission, List<MissionChecklistExecution> actual,
            List<com.ondemandmonitoring.mission.domain.MissionChecklistEvidence> links) {
        var delegated=inspectionCorrections.delegatedExecutions(mission.getId());
        return !actual.isEmpty() && MissionEvidenceQuantityPolicy.evaluate(actual, links, delegated, evidenceService::active, false).ready()
                && actual.stream().allMatch(execution -> delegated.containsKey(execution.getId()) ||
                mission.getOrder().getId().equals(execution.getOrderId())
                && execution.getExecutionStatus().isTerminal()
                && execution.getOrderChecklistItem() != null
                && mission.getOrder().getId().equals(execution.getOrderChecklistItem().getOrder().getId())
                && evidenceService.ready(execution, links, false)
                && (execution.getExecutionStatus() != ChecklistExecutionStatus.UNABLE_TO_VERIFY
                    || execution.getUnableToVerifyReason() != null && !execution.getUnableToVerifyReason().isBlank()));
        // A flight cannot finish without at least one assigned checklist execution.
    }

    @Override
    @Transactional(readOnly = true)
    public void requireReadyForSubmission(Mission mission) {
        if (!isReadyForSubmission(mission)) {
            var quantity = MissionEvidenceQuantityPolicy.evaluate(executions.findOrderedByMissionId(mission.getId()),
                    evidenceService.active(mission.getId()), inspectionCorrections.delegatedExecutions(mission.getId()), evidenceService::active, false);
            if (!quantity.ready()) throw new ApiException(ErrorCode.EVIDENCE_MEDIA_QUANTITY_NOT_MET);
            throw new ApiException(ErrorCode.CHECKLIST_NOT_READY, readinessMessage(mission, false));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isReadyForInspectorApproval(Mission mission) {
        if (!scope.isMaterialized(mission)) return false;
        var actual = executions.findOrderedByMissionId(mission.getId());
        var links = evidenceService.active(mission.getId());
        var delegated=inspectionCorrections.delegatedExecutions(mission.getId());
        return !MissionEvidenceQuantityPolicy.customerSelectionConflict(actual, links, delegated, evidenceService::active)
                && !supplementalSelectionConflict(mission, links)
                && selectedDeliveryQuantity(actual, links, delegated).ready()
                && !inspectionCorrections.hasOpen(mission.getId()) && operationalReady(mission, actual, links)
                && actual.stream().allMatch(e -> delegated.containsKey(e.getId()) || evidenceService.readyForInspectorApproval(e, links));
    }

    @Override
    @Transactional(readOnly = true)
    public void requireReadyForInspectorApproval(Mission mission) {
        if (!scope.isMaterialized(mission)) throw new ApiException(ErrorCode.CHECKLIST_NOT_READY);
        var actual = executions.findOrderedByMissionId(mission.getId());
        var links = evidenceService.active(mission.getId());
        if (!operationalReady(mission, actual, links)) requireReadyForSubmission(mission);
        inspectionCorrections.requireResolved(mission.getId());
        var delegated=inspectionCorrections.delegatedExecutions(mission.getId());
        for (var execution : actual) {
            if (delegated.containsKey(execution.getId()) || evidenceService.readyForInspectorApproval(execution, links)) continue;
            String reason;
            if (execution.getExecutionStatus() != ChecklistExecutionStatus.COMPLETED)
                reason = "EXECUTION_NOT_COMPLETED";
            else if (execution.getAssessmentStatus() != ChecklistAssessmentStatus.COMPLIANT)
                reason = "INSPECTOR_COMPLIANT_ASSESSMENT_REQUIRED";
            else reason = evidenceService.readinessFailure(execution,
                    links.stream().filter(com.ondemandmonitoring.mission.domain.MissionChecklistEvidence::isSelectedForCustomer).toList(), true);
            throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,
                    reason == null ? "Selected customer evidence does not satisfy the saved checklist policy." : reason);
        }
        if (MissionEvidenceQuantityPolicy.customerSelectionConflict(actual, links, delegated, evidenceService::active)
                || supplementalSelectionConflict(mission, links))
            throw new ApiException(ErrorCode.CUSTOMER_MEDIA_ALREADY_SELECTED);
        if (!selectedDeliveryQuantity(actual, links, delegated).ready())
            throw new ApiException(ErrorCode.ORDER_MEDIA_QUANTITY_NOT_MET);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isReadyForFinalApproval(Mission mission) {
        if (!scope.isMaterialized(mission)) return false;
        var actual = executions.findOrderedByMissionId(mission.getId());
        var links = evidenceService.active(mission.getId());
        return legacyFinalReady(mission, actual, links);
    }

    private boolean supplementalSelectionConflict(Mission mission,
            List<com.ondemandmonitoring.mission.domain.MissionChecklistEvidence> childLinks) {
        var correction = mission.getInspectionCorrection();
        if (correction == null || correction.getMission() == null) return false;
        Mission source = correction.getMission();
        var childItems = executions.findOrderedByMissionId(mission.getId()).stream()
                .map(MissionChecklistExecution::getOrderChecklistItemId)
                .collect(java.util.stream.Collectors.toSet());
        var usedKeys = new java.util.HashSet<String>();
        for (var link : evidenceService.active(source.getId())) {
            if (link.getDetachedAt() == null && link.isSelectedForCustomer() && link.getMediaAsset() != null
                    && !childItems.contains(link.getMissionChecklistExecution().getOrderChecklistItemId())) {
                usedKeys.add(DeliveryMediaQuantityPolicy.contentKey(link.getMediaAsset()));
            }
        }
        for (var link : inspectionCorrections.selectedSupplementalEvidence(source.getId())) {
            if (link.getDetachedAt() == null && link.isSelectedForCustomer() && link.getMediaAsset() != null
                    && !mission.getId().equals(link.getMissionId())
                    && !childItems.contains(link.getMissionChecklistExecution().getOrderChecklistItemId())) {
                usedKeys.add(DeliveryMediaQuantityPolicy.contentKey(link.getMediaAsset()));
            }
        }
        if (usedKeys.isEmpty()) return false;
        return childLinks.stream().anyMatch(link ->
                link.getDetachedAt() == null && link.isSelectedForCustomer() && link.getMediaAsset() != null
                        && usedKeys.contains(DeliveryMediaQuantityPolicy.contentKey(link.getMediaAsset())));
    }

    private DeliveryMediaQuantityPolicy.Summary selectedDeliveryQuantity(
            List<MissionChecklistExecution> actual,
            List<com.ondemandmonitoring.mission.domain.MissionChecklistEvidence> links,
            java.util.Map<String, MissionChecklistExecution> delegated) {
        return MissionEvidenceQuantityPolicy.evaluate(actual, links, delegated, evidenceService::active, true);
    }

    // Existing manager recovery and historical approved results retain their original evidence semantics.
    private boolean legacyFinalReady(Mission mission, List<MissionChecklistExecution> actual,
            List<com.ondemandmonitoring.mission.domain.MissionChecklistEvidence> links) {
        return actual.stream().allMatch(execution ->
                mission.getOrder().getId().equals(execution.getOrderId())
                && (execution.getExecutionStatus().isTerminal()
                    || execution.getAssessmentStatus() != ChecklistAssessmentStatus.NOT_ASSESSED)
                && execution.getOrderChecklistItem() != null
                && mission.getOrder().getId().equals(execution.getOrderChecklistItem().getOrder().getId())
                && evidenceService.ready(execution, links, true));
    }

    @Override
    @Transactional(readOnly = true)
    public void requireReadyForFinalApproval(Mission mission) {
        if (!isReadyForFinalApproval(mission))
            throw new ApiException(ErrorCode.CHECKLIST_NOT_READY, readinessMessage(mission, true));
    }

    private String readinessMessage(Mission mission, boolean finalApproval) {
        var rows = executions.findOrderedByMissionId(mission.getId());
        var links = evidenceService.active(mission.getId());
        return rows.stream()
                .filter(execution -> !evidenceService.ready(execution, links, finalApproval))
                .filter(execution -> execution.getExecutionStatus() != ChecklistExecutionStatus.UNABLE_TO_VERIFY)
                .map(execution -> {
                    String failure = evidenceService.readinessFailure(execution, links, finalApproval);
                    if (failure != null) return failure;
                    var item = execution.getOrderChecklistItem();
                    return "Checklist item '" + item.getContent() + "' execution status "
                            + execution.getExecutionStatus() + " is not terminal.";
                })
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(finalApproval
                        ? "Approve eligible evidence media before final MissionResult approval."
                        : "Checklist assessment or eligible evidence does not satisfy the saved Order requirement.");
    }


    private void requireSameOrder(Mission mission, OrderChecklistItem item) {
        if (item == null || !Objects.equals(mission.getOrder().getId(), item.getOrder().getId()))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
    }

    private Mission requireMission(String id, boolean lock) {
        return (lock ? missions.findByIdForUpdate(id) : missions.findById(id))
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
    }

    private String trimmed(String value, int maxLength) {
        if (value == null) return null;
        if (value.length() > maxLength) throw new ApiException(ErrorCode.INVALID_REQUEST, "Checklist text is too long");
        return value.strip().isEmpty() ? null : value.strip();
    }
}
