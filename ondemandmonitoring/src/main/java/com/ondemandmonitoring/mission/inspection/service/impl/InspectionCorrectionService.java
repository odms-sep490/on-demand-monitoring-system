package com.ondemandmonitoring.mission.inspection.service.impl;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrectionEvent;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrectionItem;
import com.ondemandmonitoring.mission.inspection.dto.request.InspectionCorrectionDecision;
import com.ondemandmonitoring.mission.inspection.dto.request.InspectionCorrectionRequest;
import com.ondemandmonitoring.mission.inspection.dto.response.InspectionCorrectionResponse;
import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus;
import com.ondemandmonitoring.mission.inspection.mapper.InspectionCorrectionMapper;
import com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionEventRepository;
import com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionItemRepository;
import com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository;
import com.ondemandmonitoring.mission.inspection.service.IInspectionCorrectionService;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.*;
import com.ondemandmonitoring.mission.service.impl.MissionRuntimeGate;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InspectionCorrectionService implements IInspectionCorrectionService {
  private final MissionRepository missions;
  private final MissionResultRepository results;
  private final MissionChecklistExecutionRepository executions;
  private final MissionChecklistEvidenceRepository evidence;
  private final InspectionCorrectionRepository corrections;
  private final InspectionCorrectionItemRepository items;
  private final InspectionCorrectionEventRepository events;
  private final IMissionAuthorizationService authorization;
  private final AuthenticatedUserResolver users;
  private final IMissionChecklistScopeService scope;
  private final IChecklistEvidenceService evidencePolicy;
  private final InspectionCorrectionMapper mapper;
  private final Clock clock;
  @org.springframework.beans.factory.annotation.Autowired
  private com.ondemandmonitoring.mission.service.impl.MissionEvidenceSubmissionService submissions;
  @org.springframework.beans.factory.annotation.Autowired
  private com.ondemandmonitoring.mission.service.impl.ChecklistEvidencePolicy evidenceEligibility;
  private final com.ondemandmonitoring.order.service.IOrderExecutionCompletionPolicy aggregate;
  private final InspectionCorrectionPolicy correctionPolicy;
  private final com.ondemandmonitoring.media.repository.MediaAssetRepository media;
  @org.springframework.beans.factory.annotation.Autowired
  @org.springframework.context.annotation.Lazy
  private IMissionResultService resultWorkflow;

  @org.springframework.beans.factory.annotation.Autowired
  @org.springframework.context.annotation.Lazy
  private com.ondemandmonitoring.mission.inspection.service.IInternalInspectionMissionService draftMissions;

  @org.springframework.beans.factory.annotation.Autowired
  private com.ondemandmonitoring.mission.mapper.MissionChecklistExecutionMapper executionMapper;

  @Override
  public com.ondemandmonitoring.mission.inspection.dto.response.SupplementInspectionResponse
      supplementResult(String missionId, String id) {
    if (!authorization.canRequestInspectionCorrection(missionId)) throw denied();
    var correction = required(missionId, id);
    if (correction.getMode() != com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)
      throw conflict();
    var child = correctionPolicy.acceptedSupplement(correction);
    var links = evidencePolicy.active(child.getId());
    var rows = executions.findOrderedByMissionId(child.getId()).stream().map(execution -> {
      var row = evidencePolicy.enrich(executionMapper.toResponse(execution), execution, links);
      row.setCustomerSelectionEditable(false);
      return row;
    }).toList();
    return new com.ondemandmonitoring.mission.inspection.dto.response.SupplementInspectionResponse(
        child.getId(), child.getMissionCode(), child.getCompletedAt(), rows);
  }

  @Override
  public List<InspectionCorrectionResponse> list(String missionId) {
    missions.findById(missionId).orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
    if (!authorization.canViewMission(missionId)) throw denied();
    return corrections.findByMission_IdOrderByRequestedAtDescIdDesc(missionId).stream()
        .map(this::response)
        .toList();
  }

  @Override
  @Transactional
  public InspectionCorrectionResponse request(
      String missionId, InspectionCorrectionRequest request) {
    Mission mission = lock(missionId);
    if (!authorization.canRequestInspectionCorrection(missionId)) throw denied();
    editable(mission);
    if (request == null
        || request.clientRequestId() == null
        || request.mode() == null
        || request.items() == null
        || request.items().isEmpty()
        || request.items().size() > 100) throw invalid();
    var requested = new TreeMap<String, InspectionCorrectionRequest.Item>();
    for (var item : request.items()) {
      if (item == null
          || item.executionId() == null
          || item.expectedVersion() == null
          || item.expectedVersion() < 0
          || item.reason() == null
          || item.reason().isBlank()
          || item.reason().length() > 2000
          || item.mediaIds() == null
          || item.mediaIds().size() > 100
          || item.mediaIds().stream().anyMatch(id -> id == null || id.isBlank())
          || new HashSet<>(item.mediaIds()).size() != item.mediaIds().size()
          || requested.put(item.executionId(), item) != null) throw invalid();
    }
    var replay =
        corrections.findByMission_IdAndClientRequestId(
            missionId, request.clientRequestId().toString());
    if (replay.isPresent()) {
      var saved = items.findItems(replay.get().getId());
      if ((replay.get().getMode() != request.mode()
              && !(request.mode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT
                  && events.findByCorrection_IdOrderBySequenceNumberAsc(replay.get().getId()).stream()
                      .anyMatch(e -> "FLIGHT_REQUIRED".equals(e.getAction())))) || saved.size() != requested.size()
          || saved.stream()
              .anyMatch(
                  i -> {
                    var r = requested.get(i.getExecution().getId());
                    return r == null
                        || r.expectedVersion() != i.getRequestedExecutionVersion()
                        || !r.reason().trim().equals(i.getReason())
                        || !new TreeSet<>(r.mediaIds()).equals(new TreeSet<>(i.getMediaIds()));
                  })) throw new ApiException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
      return response(replay.get());
    }
    if (!authorization.canAssessMonitoringChecklist(missionId)) throw denied();
    if (mission.getInspectionCorrection() != null
        && request.mode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)
      throw new ApiException(ErrorCode.INVALID_REQUEST,
          "An internal supplemental flight must be failed and replaced from its original correction when another flight is required");
    if (corrections.existsByActiveMissionId(missionId)) throw conflict();
    var actual =
        executions.findOrderedByMissionId(missionId).stream()
            .collect(java.util.stream.Collectors.toMap(MissionChecklistExecution::getId, e -> e));
    var links = evidence.findActiveByMissionId(missionId);
    var frozen = correctionPolicy.delegatedExecutions(missionId);
    var failed = actual.values().stream()
        .filter(e -> !frozen.containsKey(e.getId()))
        .filter(e -> e.getAssessmentStatus() == ChecklistAssessmentStatus.NON_COMPLIANT
            || (e.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY
                && e.getAssessmentStatus() != ChecklistAssessmentStatus.COMPLIANT))
        .map(MissionChecklistExecution::getId).collect(java.util.stream.Collectors.toSet());
    if (!failed.equals(requested.keySet()))
      throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,
          "Request correction for every failed or unable-to-verify checklist and exclude compliant or unassessed checklists");
    if (request.mode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT
        && requested.values().stream().anyMatch(entry -> {
          var ex = actual.get(entry.executionId());
          return ex != null && ex.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY;
        })) {
      throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,
          "Unable-to-verify checklists require a supplemental flight");
    }
    var snapshots = new HashMap<String, com.ondemandmonitoring.mission.inspection.domain.InspectionRejectionSnapshot>();
    var now = Instant.now(clock);
    for (var entry : requested.values()) {
      var execution = actual.get(entry.executionId());
      if (frozen.containsKey(entry.executionId()))
        throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED);
      if (execution == null
          || !missionId.equals(execution.getMissionId())
          || !mission.getOrder().getId().equals(execution.getOrderId()))
        throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_PARENT_MISMATCH);
      if (!entry.expectedVersion().equals(execution.getVersion()))
        throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
      var mediaIds =
          links.stream()
              .filter(e -> e.getMissionChecklistExecution().getId().equals(execution.getId()))
              .map(e -> e.getMediaAsset().getId())
              .collect(java.util.stream.Collectors.toSet());
      if (!mediaIds.containsAll(entry.mediaIds())) throw new ApiException(ErrorCode.EVIDENCE_NOT_FOUND);
      boolean requireSelection = request.mode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT
          || (execution.getExecutionStatus() != ChecklistExecutionStatus.UNABLE_TO_VERIFY && !mediaIds.isEmpty());
      snapshots.put(entry.executionId(), InspectionReplacementPolicy.snapshot(entry.executionId(), entry.reason(), entry.mediaIds(), links, requireSelection));
    }
    for (var entry : requested.values()) {
      var execution = actual.get(entry.executionId());
      if (execution.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY
          && execution.getAssessmentStatus() != ChecklistAssessmentStatus.NON_COMPLIANT) {
        execution.setAssessmentStatus(ChecklistAssessmentStatus.NON_COMPLIANT);
        execution.setAssessmentNote(entry.reason().trim());
        execution.setAssessedBy(users.getCurrentUserId());
        execution.setAssessedAt(now);
        executions.saveAndFlush(execution);
      }
    }
    var correction = new InspectionCorrection();
    correction.setMission(mission);
    correction.setActiveMissionId(missionId);
    correction.setClientRequestId(request.clientRequestId().toString());
    correction.setMode(request.mode());
    correction.setStatus(InspectionCorrectionStatus.OPEN);
    correction.setRequestedAt(now);
    correction.setRequestedBy(users.getCurrentUserId());
    corrections.saveAndFlush(correction);
    for (var entry : requested.values()) {
      var row = new InspectionCorrectionItem();
      row.setCorrection(correction);
      row.setExecution(actual.get(entry.executionId()));
      row.setRequestedExecutionVersion(entry.expectedVersion());
      row.setContentSnapshot(row.getExecution().getOrderChecklistItem().getContent());
      row.setReason(entry.reason().trim());
      row.setRejectionSnapshot(snapshots.get(entry.executionId()));
      row.setMediaIds(List.copyOf(new TreeSet<>(entry.mediaIds())));
      items.save(row);
    }
    items.flush();
    event(correction, "REQUESTED", null);
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)
      draftMissions.ensureDraft(missionId, correction.getId(), false);
    return response(correction);
  }

  @Override
  @Transactional
  public InspectionCorrectionResponse resubmit(
      String missionId, String id, InspectionCorrectionDecision decision) {
    var mission = lock(missionId);
    if (!authorization.canAttachChecklistEvidence(missionId)) throw denied();
    var correction = required(missionId, id);
    editable(mission);
    version(correction, decision);
    if (correction.getStatus() != InspectionCorrectionStatus.OPEN) throw conflict();
    // Do not change assessments: only the assigned Inspector can accept the repaired work.
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)
      correctionPolicy.acceptedSupplement(correction);
    else
      for (var item : items.findItems(id))
        if (!evidencePolicy.ready(item.getExecution(), evidencePolicy.active(missionId), false)
            || !evidencePolicy.evidenceRequirementsSatisfied(item.getExecution(), evidencePolicy.active(missionId), false))
          throw new ApiException(ErrorCode.CHECKLIST_NOT_READY);
    var activeLinks = evidencePolicy.active(missionId);
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT
        && items.findItems(id).stream().flatMap(i -> activeLinks.stream()
            .filter(l -> i.getExecution().getId().equals(l.getMissionChecklistExecution().getId())))
            .anyMatch(l -> evidenceEligibility.ineligibilityReason(l.getMediaAsset(), false) != null))
      throw new ApiException(ErrorCode.CHECKLIST_NOT_READY);
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT) {
      var replacements = new HashSet<>(replacementMediaIds(correction));
      boolean missingNewEvidence = items.findItems(id).stream()
          .filter(item -> item.getExecution().getAssessmentStatus() != ChecklistAssessmentStatus.COMPLIANT)
          .anyMatch(item -> !InspectionReplacementPolicy.progress(item, activeLinks, replacements, evidenceEligibility).ready());
      if (missingNewEvidence) throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,
          "Replace every failed image/video with enough distinct new validated files and detach the failed evidence");
    }
    submissions.capture(mission, "correction:" + id + ":" + correction.getVersion(), id);
    // Only failed work is reassessed. Preserve accepted checklist decisions and their delivery selections.
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT) {
      for (var item : items.findItems(id)) {
        var execution = item.getExecution();
        if (execution.getAssessmentStatus() == ChecklistAssessmentStatus.NON_COMPLIANT) {
          execution.setAssessmentStatus(ChecklistAssessmentStatus.NOT_ASSESSED);
          execution.setAssessmentNote(null);
          execution.setAssessedBy(null);
          execution.setAssessedAt(null);
        }
      }
      executions.flush();
    }
    correction.setStatus(InspectionCorrectionStatus.SUBMITTED);
    corrections.saveAndFlush(correction);
    event(correction, "RESUBMITTED", decision.note().trim());
    return response(correction);
  }

  @Override
  @Transactional
  public void reconcileChecklistReview(String missionId) {
    var mission = lock(missionId);
    if (!authorization.canAssessMonitoringChecklist(missionId)) throw denied();
    editable(mission);
    var correction = corrections.findByMission_IdOrderByRequestedAtDescIdDesc(missionId).stream()
        .filter(row -> row.getStatus() == InspectionCorrectionStatus.SUBMITTED
            && row.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT)
        .findFirst().orElse(null);
    if (correction == null) return;
    var requested = items.findItems(correction.getId());
    if (requested.isEmpty() || requested.stream().anyMatch(item ->
        item.getExecution().getAssessmentStatus() == ChecklistAssessmentStatus.NOT_ASSESSED)) return;
    var failed = requested.stream().filter(item ->
        item.getExecution().getAssessmentStatus() == ChecklistAssessmentStatus.NON_COMPLIANT).toList();
    if (!failed.isEmpty()) {
      if (failed.stream().anyMatch(item -> item.getExecution().getAssessmentNote() == null
          || item.getExecution().getAssessmentNote().isBlank())) return;
      // A failed reinspection needs an explicit, versioned selection of rejected files.
      // Never reopen automatically from checklist assessment alone.
      return;
    }
    var links = evidencePolicy.active(missionId);
    if (requested.stream().anyMatch(item ->
        !evidencePolicy.readyForInspectorApproval(item.getExecution(), links))) return;
    correction.setStatus(InspectionCorrectionStatus.RESOLVED);
    correction.setActiveMissionId(null);
    correction.setResolvedAt(Instant.now(clock));
    corrections.saveAndFlush(correction);
    event(correction, "RESOLVED", "Checklist review completed");
  }

  @Override
  @Transactional
  public InspectionCorrectionResponse resolve(
      String missionId, String id, InspectionCorrectionDecision decision) {
    var mission = lock(missionId);
    if (!authorization.canAssessMonitoringChecklist(missionId)) throw denied();
    var correction = required(missionId, id);
    editable(mission);
    version(correction, decision);
    if (correction.getStatus() != InspectionCorrectionStatus.SUBMITTED) throw conflict();
    var links = evidencePolicy.active(missionId);
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)
      correctionPolicy.acceptedSupplement(correction);
    else if (items.findItems(id).stream()
        .anyMatch(i -> !evidencePolicy.readyForInspectorApproval(i.getExecution(), links)))
      throw new ApiException(ErrorCode.CHECKLIST_NOT_READY);
    correction.setStatus(InspectionCorrectionStatus.RESOLVED);
    correction.setActiveMissionId(null);
    correction.setResolvedAt(Instant.now(clock));
    corrections.saveAndFlush(correction);
    event(correction, "RESOLVED", decision.note().trim());
    return response(correction);
  }

  @Override
  @Transactional
  public InspectionCorrectionResponse returnToStaff(
      String missionId, String id, InspectionCorrectionDecision decision) {
    var mission = lock(missionId);
    if (!authorization.canAssessMonitoringChecklist(missionId)) throw denied();
    var correction = required(missionId, id);
    editable(mission);
    version(correction, decision);
    if (correction.getStatus() != InspectionCorrectionStatus.SUBMITTED) throw conflict();
    if (correction.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)
      throw new ApiException(ErrorCode.INVALID_REQUEST, "Supplemental checklist acceptance belongs to its assigned Inspector");
    var nextMode = decision.mode() == null
        ? com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT : decision.mode();
    boolean flight = nextMode == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT;
    if (flight && mission.getInspectionCorrection() != null)
      throw new ApiException(ErrorCode.INVALID_REQUEST, "Nested internal correction missions are not supported");
    var currentItems = items.findItems(id);
    var failedItems = currentItems.stream().filter(item -> item.getExecution().getAssessmentStatus() == ChecklistAssessmentStatus.NON_COMPLIANT).toList();
    if (currentItems.stream().anyMatch(item -> item.getExecution().getAssessmentStatus() == ChecklistAssessmentStatus.NOT_ASSESSED)
        || failedItems.isEmpty() || decision.items() == null || decision.items().size() != failedItems.size()) throw invalid();
    var updates = new HashMap<String, com.ondemandmonitoring.mission.inspection.dto.request.InspectionCorrectionRequest.Item>();
    for (var update : decision.items()) {
      if (update == null || update.executionId() == null || update.expectedVersion() == null || update.reason() == null
          || update.reason().isBlank() || update.reason().length() > 2000 || update.mediaIds() == null
          || (!flight && update.mediaIds().isEmpty()) || update.mediaIds().size() > 100
          || update.mediaIds().stream().anyMatch(value -> value == null || value.isBlank())
          || new HashSet<>(update.mediaIds()).size() != update.mediaIds().size()
          || updates.put(update.executionId(), update) != null) throw invalid();
    }
    var activeLinks = evidence.findActiveByMissionId(missionId);
    for (var item : failedItems) {
      var update = updates.remove(item.getExecution().getId());
      if (update == null) throw invalid();
      if (!update.expectedVersion().equals(item.getExecution().getVersion())) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
      boolean selectionRequired = !flight || activeLinks.stream().anyMatch(link -> link.getDetachedAt() == null
          && item.getExecution().getId().equals(link.getMissionChecklistExecution().getId()));
      item.setRejectionSnapshot(InspectionReplacementPolicy.snapshot(item.getExecution().getId(), update.reason(), update.mediaIds(), activeLinks, selectionRequired));
    }
    if (!updates.isEmpty()) throw invalid();
    items.flush();
    correction.setMode(nextMode);
    correction.setStatus(InspectionCorrectionStatus.OPEN);
    corrections.saveAndFlush(correction);
    event(correction, "RETURNED", decision.note().trim());
    if (flight) {
      event(correction, "FLIGHT_REQUIRED", decision.note().trim());
      draftMissions.ensureDraft(missionId, id, false);
    }
    return response(correction);
  }

  @Override
  @Transactional
  public InspectionCorrectionResponse requireFlight(String missionId, String id, InspectionCorrectionDecision decision) {
    var mission = lock(missionId);
    if (!authorization.canAttachChecklistEvidence(missionId)) throw denied();
    var correction = required(missionId, id);
    editable(mission);
    version(correction, decision);
    if (correction.getStatus() != InspectionCorrectionStatus.OPEN
        || correction.getMode() != com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT)
      throw conflict();
    if (mission.getInspectionCorrection() != null)
      throw new ApiException(ErrorCode.INVALID_REQUEST,
          "Replace the failed supplemental flight from its original correction");
    correction.setMode(com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT);
    corrections.saveAndFlush(correction);
    event(correction, "FLIGHT_REQUIRED", decision.note().trim());
    draftMissions.ensureDraft(missionId, id, false);
    return response(correction);
  }

  @Override
  @Transactional
  public void registerAcceptedSupplement(Mission child) {
    if (child.getInspectionCorrection() == null) return;
    var sourceId = child.getInspectionCorrection().getMission().getId();
    var source = lock(sourceId);
    var correction = required(sourceId, child.getInspectionCorrection().getId());
    // Old failed/replaced attempts cannot satisfy the currently linked correction.
    if (correction.getMode() != com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT
        || correction.getSupplementalMission() == null
        || !child.getId().equals(correction.getSupplementalMission().getId())) throw conflict();
    if (correction.getStatus() == InspectionCorrectionStatus.RESOLVED) {
      resultWorkflow.completeSupplementedSource(child);
      return;
    }
    editable(source);
    correctionPolicy.acceptedSupplement(correction);
    submissions.capture(correction.getMission(), "supplement-approved:" + child.getId(), correction.getId());
    correction.setStatus(InspectionCorrectionStatus.RESOLVED);
    correction.setActiveMissionId(null);
    correction.setResolvedAt(Instant.now(clock));
    corrections.saveAndFlush(correction);
    event(correction, "SUPPLEMENT_ACCEPTED", child.getMissionCode());
    resultWorkflow.completeSupplementedSource(child);
  }

  @Override
  @Transactional
  public InspectionCorrectionResponse synchronizeSupplement(String missionId, String id) {
    lock(missionId);
    if (!authorization.canRequestInspectionCorrection(missionId)) throw denied();
    var correction = required(missionId, id);
    if (correction.getSupplementalMission() == null) throw conflict();
    registerAcceptedSupplement(correction.getSupplementalMission());
    return response(correction);
  }

  @Override
  public void requireResolved(String missionId) {
    if (corrections.existsByActiveMissionId(missionId))
      throw new ApiException(ErrorCode.INSPECTION_CORRECTION_PENDING);
  }

  private Mission lock(String missionId) {
    var orderId =
        missions
            .findOrderIdByMissionId(missionId)
            .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
    return aggregate.lockAggregate(orderId).missions().stream()
        .filter(m -> missionId.equals(m.getId()))
        .findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
  }

  private void editable(Mission mission) {
    if (mission.getActualEndAt() == null
        || mission.getCancellationAt() != null
        || mission.getStatus() != MissionStatus.IN_PROGRESS)
      throw new ApiException(ErrorCode.MISSION_STATUS_INVALID);
    MissionRuntimeGate.requireFinalizedStructure(mission);
    scope.requireMaterialized(mission);
    if (results
        .findByMissionId(mission.getId())
        .map(
            r ->
                r.getApprovalStatus() == MissionResultApprovalStatus.APPROVED
                    || r.getApprovalStatus()
                        == MissionResultApprovalStatus.PENDING_MANAGER_APPROVAL)
        .orElse(false)) throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED);
  }

  private InspectionCorrection required(String missionId, String id) {
    var row =
        corrections.findById(id).orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
    if (!missionId.equals(row.getMission().getId())) throw denied();
    return row;
  }

  private void version(InspectionCorrection correction, InspectionCorrectionDecision request) {
    if (request == null
        || request.expectedVersion() == null
        || request.expectedVersion() < 0
        || request.note() == null
        || request.note().isBlank()
        || request.note().length() > 2000) throw invalid();
    if (!Objects.equals(request.reviewToken(), reviewToken(correction)))
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    if (!request.expectedVersion().equals(correction.getVersion()))
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
  }

  private void event(InspectionCorrection correction, String action, String note) {
    var event = new InspectionCorrectionEvent();
    event.setCorrection(correction);
    event.setSequenceNumber(Math.incrementExact(events.countByCorrection_Id(correction.getId())));
    event.setAction(action);
    if ("REQUESTED".equals(action) || "RETURNED".equals(action)) event.setRejectionSnapshot(items.findItems(correction.getId()).stream()
        .map(item -> new com.ondemandmonitoring.mission.inspection.domain.InspectionRejectionSnapshot.Entry(item.getExecution().getId(), item.getRejectionSnapshot())).toList());
    event.setActor(users.getCurrentUserId());
    event.setOccurredAt(Instant.now(clock));
    event.setNote(note);
    events.saveAndFlush(event);
  }

  private List<String> replacementMediaIds(InspectionCorrection row) {
    if (row.getMode() != com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT)
      return List.of();
    Instant since = events.findByCorrection_IdOrderBySequenceNumberAsc(row.getId()).stream()
        .filter(event -> "RETURNED".equals(event.getAction()))
        .map(InspectionCorrectionEvent::getOccurredAt)
        .max(Comparator.naturalOrder()).orElse(row.getRequestedAt());
    return media.findValidatedCorrectionUploadIds(row.getMission().getId(), row.getId(), since);
  }

  private InspectionCorrectionResponse response(InspectionCorrection row) {
    var newIds = new HashSet<>(replacementMediaIds(row));
    var activeLinks = evidencePolicy.active(row.getMission().getId());
    return new InspectionCorrectionResponse(
        row.getId(),
        row.getMission().getId(),
        row.getVersion() == null ? 0 : row.getVersion(),
        row.getStatus(),
        row.getMode(),
        reviewToken(row),
        row.getRequestedBy(),
        row.getRequestedAt(),
        row.getResolvedAt(),
        row.getSupplementalMission() == null ? null : row.getSupplementalMission().getId(),
        row.getSupplementalMission() == null ? null : row.getSupplementalMission().getMissionCode(),
        row.getSupplementalMission() == null
            ? null
            : row.getSupplementalMission().getStatus().name(),
        items.findItems(row.getId()).stream().map(item -> {
          var mapped = mapper.item(item); var snapshot = item.getRejectionSnapshot();
          var progress = row.getMode() == com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode.DOSSIER_ADJUSTMENT
              ? InspectionReplacementPolicy.progress(item, activeLinks, newIds, evidenceEligibility) : null;
          return new InspectionCorrectionResponse.Item(mapped.executionId(), mapped.orderChecklistItemId(), mapped.content(),
              mapped.requestedExecutionVersion(), snapshot == null ? mapped.reason() : snapshot.reason(),
              snapshot == null ? mapped.mediaIds() : snapshot.files().stream().map(com.ondemandmonitoring.mission.inspection.domain.InspectionRejectionSnapshot.File::mediaId).toList(), progress);
        }).toList(),
        events.findByCorrection_IdOrderBySequenceNumberAsc(row.getId()).stream()
            .map(mapper::event)
            .toList(),
        List.copyOf(newIds));
  }

  private String reviewToken(InspectionCorrection row) {
    var versions = new TreeMap<String, Long>();
    items
        .findItems(row.getId())
        .forEach(i -> versions.put(i.getExecution().getId(), i.getExecution().getVersion()));
    if (row.getSupplementalMission() != null) {
      executions
          .findOrderedByMissionId(row.getSupplementalMission().getId())
          .forEach(e -> versions.put(e.getId(), e.getVersion()));
      results
          .findByMissionId(row.getSupplementalMission().getId())
          .ifPresent(result -> versions.put("result:" + result.getId(), result.getVersion()));
    }
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(versions.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private ApiException denied() {
    return new ApiException(ErrorCode.ACCESS_DENIED);
  }

  private ApiException invalid() {
    return new ApiException(ErrorCode.INVALID_REQUEST);
  }

  private ApiException conflict() {
    return new ApiException(ErrorCode.INSPECTION_CORRECTION_STATE_CONFLICT);
  }
}
