package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy;
import com.ondemandmonitoring.ai.client.ChecklistImageVisionClient;
import com.ondemandmonitoring.media.domain.*;
import com.ondemandmonitoring.media.enums.MediaDerivativeStatus;
import com.ondemandmonitoring.media.enums.MediaStatus;
import com.ondemandmonitoring.media.repository.MediaAssetRepository;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.media.service.impl.MediaDerivativeServiceImpl;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.dto.request.*;
import com.ondemandmonitoring.mission.dto.response.*;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.mapper.ChecklistEvidenceMapper;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.*;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.RequiredEvidenceType;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ChecklistEvidenceServiceImpl implements IChecklistEvidenceService {
    private final MissionRepository missions;
    @Autowired private com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard inspectionMutation;
    private final MissionChecklistExecutionRepository executions;
    private final MissionChecklistEvidenceRepository evidence;
    private final MediaAssetRepository media;
    private final MissionResultRepository results;
    private final IMissionAuthorizationService authorization;
    private final AuthenticatedUserResolver currentUser;
    private final ChecklistEvidencePolicy policy;
    private final ChecklistEvidenceMapper mapper;
    private final IMediaObjectStorage storage;
    private final MediaDerivativeServiceImpl derivatives;
    private final com.ondemandmonitoring.order.repository.OrderRepository orders;
    private final com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository publishedEvidence;
    private final ChecklistDeliverySuggestionPolicy deliverySuggestions;
    @Autowired(required = false)
    private com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository correctionRepository;
    @Autowired(required = false)
    private com.ondemandmonitoring.media.service.IMediaOrphanCleanupService orphanCleanup;

    /** Replace this execution's customer selection; unselected attachments remain staff reserve evidence. */
    @Override
    @Transactional
    public List<ChecklistEvidenceResponse> selectForCustomer(String missionId, String executionId,
            ChecklistCustomerSelectionRequest request) {
        if (request == null) throw new ApiException(ErrorCode.INVALID_REQUEST);
        return applyCustomerAllocation(missionId, new MissionCustomerAllocationRequest(List.of(
                new MissionCustomerAllocationRequest.Selection(executionId, request.expectedVersion(), request.evidenceIds())), request.confirmSurplus()));
    }

    @Override
    @Transactional
    public List<ChecklistEvidenceResponse> applyCustomerAllocation(String missionId, MissionCustomerAllocationRequest request) {
        // All selection writers and publication serialize on the same Order -> Mission locks.
        String orderId=missions.findOrderIdByMissionId(missionId).orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        orders.findByIdForUpdate(orderId).orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        Mission mission=mission(missionId,true);
        if (!orderId.equals(mission.getOrder().getId())) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        boolean approvedCorrection=requireEditableSelection(missionId);
        if (request==null || request.selections()==null || request.selections().isEmpty() || request.selections().size()>500)
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        Map<String, Set<String>> requested=new LinkedHashMap<>();
        Map<String,MissionChecklistExecution> targets=new LinkedHashMap<>();
        var all=active(missionId);
        for (var next:request.selections()) {
            if (next==null || next.executionId()==null || next.executionId().isBlank() || next.expectedVersion()==null || next.expectedVersion()<0
                    || next.evidenceIds()==null || next.evidenceIds().size()>1000 || next.evidenceIds().stream().anyMatch(id -> id==null || id.isBlank())
                    || new HashSet<>(next.evidenceIds()).size()!=next.evidenceIds().size() || requested.containsKey(next.executionId()))
                throw new ApiException(ErrorCode.INVALID_REQUEST);
            var execution=validateExecution(mission,executions.findByIdForUpdate(next.executionId()).orElseThrow(() -> new ApiException(ErrorCode.CHECKLIST_EXECUTION_NOT_FOUND)));
            version(execution,next.expectedVersion()); requireCompliantSelection(execution);
            var applicable=all.stream().filter(e -> execution.getId().equals(e.getMissionChecklistExecution().getId())).toList();
            Set<String> ids=new HashSet<>(next.evidenceIds());
            var selected=applicable.stream().filter(e -> ids.contains(e.getId())).toList();
            if (selected.size()!=ids.size()) throw new ApiException(ErrorCode.INVALID_REQUEST,"Evidence must be active and belong to this mission and execution");
            var item=execution.getOrderChecklistItem();
            for (var link:selected.stream().sorted(Comparator.comparing(e -> e.getMediaAsset().getId())).toList()) {
                var asset=media.findByIdForUpdate(link.getMediaAsset().getId()).orElseThrow(() -> new ApiException(ErrorCode.MEDIA_NOT_FOUND));
                if (!eligibleForSelection(missionId,selectionType(item),asset)) throw new ApiException(ErrorCode.EVIDENCE_NOT_ELIGIBLE);
            }
            if (approvedCorrection && !evidenceRequirementsSatisfied(execution,selected,true))
                throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,"An approved mission must retain a complete customer selection satisfying its saved evidence policy");
            boolean surplus=item.getEvidencePolicyVersion()==3
                    ? selected.stream().filter(e -> "IMAGE".equals(e.getMediaAsset().getType())).count()>item.getMinimumImageCount()
                        || selected.stream().filter(e -> "VIDEO".equals(e.getMediaAsset().getType())).count()>item.getMinimumVideoCount()
                    : selected.size()>item.getMinimumEvidenceCount();
            if (surplus && !request.confirmSurplus()) throw new ApiException(ErrorCode.DELIVERY_SURPLUS_CONFIRMATION_REQUIRED);
            requested.put(execution.getId(),ids); targets.put(execution.getId(),execution);
        }
        Set<String> unique=new HashSet<>();
        seedCrossMissionSelections(mission, targets.values().stream()
                .map(MissionChecklistExecution::getOrderChecklistItemId)
                .collect(java.util.stream.Collectors.toSet()), unique);
        for (var link:all) {
            String executionId=link.getMissionChecklistExecution().getId();
            boolean selected=requested.containsKey(executionId) ? requested.get(executionId).contains(link.getId()) : link.isSelectedForCustomer();
            if (selected && !unique.add(DeliveryMediaQuantityPolicy.contentKey(link.getMediaAsset())))
                throw new ApiException(ErrorCode.CUSTOMER_MEDIA_ALREADY_SELECTED);
        }
        // No entity is changed until every version, permission, quota and uniqueness check succeeds.
        Instant now=Instant.now(); Set<String> changed=new HashSet<>();
        for (var link:all) {
            String executionId=link.getMissionChecklistExecution().getId();
            if (!requested.containsKey(executionId)) continue;
            boolean selected=requested.get(executionId).contains(link.getId());
            if (selected==link.isSelectedForCustomer()) continue;
            link.setSelectedForCustomer(selected); link.setSelectedBy(selected?currentUser.getCurrentUserId():null);
            link.setSelectedAt(selected?now:null); changed.add(executionId);
        }
        if (!changed.isEmpty()) {
            evidence.saveAllAndFlush(all);
            changed.stream().sorted().forEach(id -> touch(targets.get(id),false));
        }
        return all.stream().filter(e -> requested.containsKey(e.getMissionChecklistExecution().getId())).map(this::toResponse).toList();
    }

    @Override
    public MissionCustomerAllocationResponse getCustomerAllocation(String missionId) {
        var mission=mission(missionId,false); requireEditableSelection(missionId);
        var rows=executions.findOrderedByMissionId(missionId);
        if (rows.isEmpty()) throw new ApiException(ErrorCode.CHECKLIST_NOT_READY);
        rows.forEach(row -> { validateExecution(mission,row); requireCompliantSelection(row); });
        var links=active(missionId);
        Map<String,List<MissionChecklistEvidence>> candidates=new LinkedHashMap<>();
        Map<String,List<DeliveryMediaQuantityPolicy.File>> bundles=new LinkedHashMap<>();
        for (var row:rows) {
            var eligible=links.stream().filter(e -> row.getId().equals(e.getMissionChecklistExecution().getId())
                    && eligibleForSelection(missionId,selectionType(row.getOrderChecklistItem()),e.getMediaAsset()))
                    .sorted(Comparator.comparing(MissionChecklistEvidence::isSelectedForCustomer).reversed().thenComparing(MissionChecklistEvidence::getId)).toList();
            candidates.put(row.getId(),eligible);
            bundles.put(row.getOrderChecklistItemId(),eligible.stream().map(e -> DeliveryMediaQuantityPolicy.file(e.getMediaAsset())).toList());
        }
        var context=new DeliveryMediaQuantityPolicy.Context(rows.stream().map(e -> DeliveryMediaQuantityPolicy.requirement(e.getOrderChecklistItem())).toList(),Map.of(),0,0);
        var allocated=DeliveryMediaQuantityPolicy.allocate(context,bundles);
        var selections=rows.stream().map(row -> new MissionCustomerAllocationRequest.Selection(row.getId(),row.getVersion(),
                allocated.get(row.getOrderChecklistItemId()).stream().map(file -> candidates.get(row.getId()).stream()
                        .filter(e -> DeliveryMediaQuantityPolicy.contentKey(e.getMediaAsset()).equals(file.key())).findFirst().orElseThrow().getId()).toList())).toList();
        return new MissionCustomerAllocationResponse(selections,DeliveryMediaQuantityPolicy.evaluate(context,allocated));
    }

    @Override
    public ChecklistDeliverySuggestionResponse getDeliverySuggestion(String missionId, String executionId) {
        Mission mission = mission(missionId, false);
        requireEditableSelection(missionId);
        var execution = execution(mission, executionId);
        requireCompliantSelection(execution);
        var item = execution.getOrderChecklistItem();
        var type = selectionType(item);
        var applicable = activeForExecution(missionId, executionId);
        var images = applicable.stream()
                .filter(link -> "IMAGE".equals(link.getMediaAsset().getType()))
                .filter(link -> eligibleForSelection(missionId, type, link.getMediaAsset()))
                .toList();
        Set<String> occupied=active(missionId).stream().filter(e -> e.isSelectedForCustomer() && !executionId.equals(e.getMissionChecklistExecution().getId()))
                .map(e -> DeliveryMediaQuantityPolicy.contentKey(e.getMediaAsset())).collect(java.util.stream.Collectors.toSet());
        images=images.stream().filter(e -> !occupied.contains(DeliveryMediaQuantityPolicy.contentKey(e.getMediaAsset()))).toList();
        var suggestion = deliverySuggestions.suggest(execution, images, requiredSuggestionImages(execution, type, applicable));
        return suggestion.withContentAssessmentAvailable(
                !ChecklistImageRubrics.forChecklist(item).isEmpty()
                && images.stream().map(MissionChecklistEvidence::getMediaAsset).anyMatch(ChecklistEvidenceServiceImpl::hasAssessmentPreview));
    }

    @Override
    public ChecklistImageAssessmentTarget resolveContentAssessment(String missionId, String executionId,
            String evidenceId, ChecklistImageContentAssessmentRequest request) {
        var mission = mission(missionId, false);
        requireEditableSelection(missionId);
        var execution = execution(mission, executionId);
        version(execution, request.expectedVersion());
        requireCompliantSelection(execution);
        var link = evidence.findById(evidenceId)
                .filter(candidate -> candidate.getDetachedAt() == null && missionId.equals(candidate.getMissionId())
                        && executionId.equals(candidate.getMissionChecklistExecution().getId()))
                .orElseThrow(() -> new ApiException(ErrorCode.MEDIA_NOT_FOUND));

        var item = execution.getOrderChecklistItem();
        var asset = link.getMediaAsset();
        if (!"IMAGE".equals(asset.getType()) || !eligibleForSelection(missionId, selectionType(item), asset))
            throw new ApiException(ErrorCode.EVIDENCE_NOT_ELIGIBLE);
        var criteria = ChecklistImageRubrics.forChecklist(item);
        if (!ChecklistImageRubrics.enabled(item))
            throw new ApiException(ErrorCode.CHECKLIST_IMAGE_ASSESSMENT_DISABLED);
        if (criteria.isEmpty())
            throw new ApiException(ErrorCode.INVALID_REQUEST, "This checklist does not have a visual assessment rubric");
        if (!hasAssessmentPreview(asset))
            throw new ApiException(ErrorCode.MEDIA_DERIVATIVE_UNAVAILABLE);
        return new ChecklistImageAssessmentTarget(execution.getVersion(), link.getId(), asset.getS3Bucket(),
                asset.getPreviewKey(), criteria, assessmentContext(item));
    }

    private static ChecklistImageVisionClient.ChecklistContext assessmentContext(OrderChecklistItem item) {
        var outputs = item.getExpectedOutputsSnapshot();
        return new ChecklistImageVisionClient.ChecklistContext(
                item.getContent(), item.getDescriptionSnapshot(), outputs == null ? List.of() : List.copyOf(outputs));
    }

    private static boolean hasAssessmentPreview(MediaAsset asset) {
        String preview = asset.getPreviewKey();
        Long size = asset.getPreviewSizeBytes();
        return asset.getDerivativeStatus() == MediaDerivativeStatus.READY
                && asset.getS3Bucket() != null && !asset.getS3Bucket().isBlank()
                && preview != null && !preview.isBlank() && !preview.equals(asset.getS3Key())
                && (size == null || size > 0 && size <= ChecklistImageVisionClient.MAX_JPEG_BYTES);
    }

    private int requiredSuggestionImages(MissionChecklistExecution execution, RequiredEvidenceType type,
            List<MissionChecklistEvidence> applicable) {
        var item = execution.getOrderChecklistItem();
        if (!policy.mediaTypeMatches(type, "IMAGE")) return 0;
        if (item.getEvidencePolicyVersion() == 3) return Math.max(0, item.getMinimumImageCount());
        int savedMinimum = item.getMinimumEvidenceCount();
        int minimum = switch (item.getEvidencePolicyVersion()) {
            case 1 -> savedMinimum == 1 ? 1 : 0;
            case 2 -> savedMinimum >= 1 && savedMinimum <= 50 ? savedMinimum : 0;
            default -> 0;
        };
        if (minimum == 0 || type == RequiredEvidenceType.IMAGE) return minimum;
        int selectedVideos = policy.eligibleDistinctCount(
                applicable.stream().filter(MissionChecklistEvidence::isSelectedForCustomer).toList(),
                execution.getId(), RequiredEvidenceType.VIDEO, true);
        return Math.max(type == RequiredEvidenceType.IMAGE_AND_VIDEO ? 1 : 0, minimum - selectedVideos);
    }

    private List<MissionChecklistEvidence> activeForExecution(String missionId, String executionId) {
        return active(missionId).stream()
                .filter(link -> link.getDetachedAt() == null && executionId.equals(link.getMissionChecklistExecution().getId()))
                .toList();
    }

    private static RequiredEvidenceType selectionType(OrderChecklistItem item) {
        return item.getEvidencePolicyVersion() == 1 ? RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
    }

    private boolean eligibleForSelection(String missionId, RequiredEvidenceType type, MediaAsset asset) {
        return missionId.equals(asset.getMissionId())
                && policy.mediaTypeMatches(type, asset.getType()) && policy.ineligibilityReason(asset, true) == null;
    }

    private static void requireCompliantSelection(MissionChecklistExecution execution) {
        if (execution.getAssessmentStatus() != ChecklistAssessmentStatus.COMPLIANT)
            throw new ApiException(ErrorCode.CHECKLIST_NOT_READY,
                    "Only a compliant checklist can select evidence for Customer delivery");
    }

    @Override
    @Transactional
    public List<ChecklistEvidenceResponse> attach(String missionId, BatchChecklistEvidenceRequest request) {
        Mission mission = requireAttachPermission(missionId);
        if (request == null || request.mediaId() == null || request.mediaId().isBlank()
                || request.targets() == null || request.targets().size() != 1)
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        var target = request.targets().getFirst();
        if (target == null || invalidExecution(target.executionId(), target.expectedVersion()))
            throw new ApiException(ErrorCode.INVALID_REQUEST);

        var asset = attachableMedia(missionId, request.mediaId());
        var execution = editableExecution(mission, target.executionId());
        requireMatchingType(execution, asset);
        var existing = evidence.findByMissionIdAndMediaAsset_IdAndDetachedAtIsNull(missionId, asset.getId());
        if (!existing.isEmpty()) {
            var sameTarget = existing.stream()
                    .filter(link -> execution.getId().equals(link.getMissionChecklistExecution().getId()))
                    .findFirst().orElseThrow(() -> new ApiException(ErrorCode.EVIDENCE_ALREADY_ATTACHED));
            return List.of(toResponse(sameTarget));
        }
        requireStarted(mission, execution);
        version(execution, target.expectedVersion());
        if (orphanCleanup != null) orphanCleanup.cancel(asset.getId());
        return List.of(toResponse(attachLink(execution, asset, trimmed(request.note()))));
    }

    @Override
    @Transactional
    public void transfer(String missionId, TransferChecklistEvidenceRequest request) {
        Mission mission = requireAttachPermission(missionId);
        if (!authorization.canDetachChecklistEvidence(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (request == null || request.mediaId() == null || request.mediaId().isBlank()
                || invalidExecution(request.sourceExecutionId(), request.sourceExpectedVersion())
                || invalidExecution(request.targetExecutionId(), request.targetExpectedVersion())
                || request.sourceExecutionId().equals(request.targetExecutionId()))
            throw new ApiException(ErrorCode.INVALID_REQUEST);

        var asset = attachableMedia(missionId, request.mediaId());
        var source = editableExecution(mission, request.sourceExecutionId());
        var target = editableExecution(mission, request.targetExecutionId());
        version(source, request.sourceExpectedVersion());
        version(target, request.targetExpectedVersion());
        requireMatchingType(target, asset);
        var owners = evidence.findByMissionIdAndMediaAsset_IdAndDetachedAtIsNull(missionId, asset.getId());
        if (owners.size() > 1) throw new ApiException(ErrorCode.EVIDENCE_ALREADY_ATTACHED);
        var link = owners.stream().filter(e -> source.getId().equals(e.getMissionChecklistExecution().getId())).findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.EVIDENCE_NOT_FOUND));
        requireStarted(mission, target);
        detachLink(source, link, "Transferred to " + target.getId());
        attachLink(target, asset, null);
    }

    private void requireStarted(Mission mission, MissionChecklistExecution execution) {
        if (mission.getStatus() == MissionStatus.IN_PROGRESS
                && execution.getExecutionStatus() == ChecklistExecutionStatus.PENDING
                && execution.getOrderChecklistItem().getEvidencePolicyVersion() > 0)
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_TRANSITION_INVALID);
    }

    private boolean invalidExecution(String id, Long expectedVersion) {
        return id == null || id.isBlank() || expectedVersion == null || expectedVersion < 0;
    }

    private Mission requireAttachPermission(String missionId) {
        Mission mission = mission(missionId, true);
        if (!authorization.canViewMission(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        editable(missionId);
        if (!authorization.canAttachChecklistEvidence(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        return mission;
    }

    private MissionChecklistExecution editableExecution(Mission mission, String id) {
        var execution = execution(mission, id);
        inspectionMutation.requireDossierEditable(mission.getId(), id);
        return execution;
    }

    private MediaAsset attachableMedia(String missionId, String id) {
        var asset = media.findByIdForUpdate(id).orElseThrow(() -> new ApiException(ErrorCode.MEDIA_NOT_FOUND));
        if (!missionId.equals(asset.getMissionId())) throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (!policy.attachable(asset)) throw new ApiException(ErrorCode.EVIDENCE_NOT_ELIGIBLE, policy.ineligibilityReason(asset, false));
        return asset;
    }

    private void requireMatchingType(MissionChecklistExecution execution, MediaAsset asset) {
        var item = execution.getOrderChecklistItem();
        var requiredType = item.getEvidencePolicyVersion() == 1 ? RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
        if (!policy.mediaTypeMatches(requiredType, asset.getType()))
            throw new ApiException(ErrorCode.EVIDENCE_NOT_ELIGIBLE, "Checklist item '" + item.getContent() + "' requires "
                    + requiredType + " evidence; media type " + asset.getType() + " does not qualify");
    }

    private MissionChecklistEvidence attachLink(MissionChecklistExecution execution, MediaAsset asset, String note) {
        var link = new MissionChecklistEvidence();
        link.setMissionId(execution.getMissionId()); link.setMissionChecklistExecution(execution); link.setMediaAsset(asset);
        link.setAttachedBy(currentUser.getCurrentUserId()); link.setAttachedAt(Instant.now());
        link.setNote(note);
        var saved = evidence.saveAndFlush(link);
        touch(execution);
        return saved;
    }

    @Override
    @Transactional
    public void detach(String missionId, String executionId, String evidenceId, long expectedVersion, String reason) {
        Mission mission = mission(missionId, true); editable(missionId);
        if (!authorization.canViewMission(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (!authorization.canDetachChecklistEvidence(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        MissionChecklistExecution execution = execution(mission, executionId);
        inspectionMutation.requireDossierEditable(missionId,executionId);
        var link = evidence.findById(evidenceId).orElseThrow(() -> new ApiException(ErrorCode.EVIDENCE_NOT_FOUND));
        if (!missionId.equals(link.getMissionId()) || !executionId.equals(link.getMissionChecklistExecution().getId()))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        media.findByIdForUpdate(link.getMediaAsset().getId()).orElseThrow(() -> new ApiException(ErrorCode.MEDIA_NOT_FOUND));
        if (link.getDetachedAt() != null) return;
        version(execution, expectedVersion);
        detachLink(execution, link, trimmed(reason));
        if (orphanCleanup != null) orphanCleanup.request(link.getMediaAsset().getId());
    }

    private void detachLink(MissionChecklistExecution execution, MissionChecklistEvidence link, String reason) {
        link.setDetachedBy(currentUser.getCurrentUserId()); link.setDetachedAt(Instant.now());
        link.setDetachReason(reason);
        evidence.saveAndFlush(link);
        if (execution.getExecutionStatus() == ChecklistExecutionStatus.COMPLETED
                && !evidenceRequirementsSatisfied(execution, active(link.getMissionId()), false)) {
            execution.setExecutionStatus(ChecklistExecutionStatus.IN_PROGRESS);
            execution.setCompletedAt(null);
        }
        touch(execution);
    }

    @Override
    public List<ChecklistEvidenceCandidate> candidates(String missionId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new ApiException(ErrorCode.INVALID_REQUEST);
        mission(missionId, false);
        if (!authorization.canViewMission(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        var links = active(missionId);
        var executionTypes = links.stream().filter(link -> link.getDetachedAt() == null)
                .collect(java.util.stream.Collectors.toMap(
                        link -> link.getMissionChecklistExecution().getId(),
                        link -> {
                            var item = link.getMissionChecklistExecution().getOrderChecklistItem();
                            return item.getEvidencePolicyVersion() == 1 ? RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
                        }, (left, right) -> left));
        return media.findMissionCandidates(missionId, PageRequest.of(page, size)).stream().map(asset -> {
            String url = preview(asset);
            String thumbnail = derivatives.thumbnailUrl(asset);
            String reason = policy.ineligibilityReason(asset, false);
            var attachedExecutionIds = links.stream().filter(e -> asset.getId().equals(e.getMediaAsset().getId())
                    && e.getDetachedAt() == null).map(e -> e.getMissionChecklistExecution().getId()).distinct().toList();
            var wrongTypeForAnyExisting = attachedExecutionIds.stream()
                    .map(executionTypes::get).filter(Objects::nonNull)
                    .anyMatch(type -> !policy.mediaTypeMatches(type, asset.getType()));
            if (reason == null && wrongTypeForAnyExisting) reason = "EVIDENCE_TYPE_NOT_ELIGIBLE";
            return new ChecklistEvidenceCandidate(asset.getId(), asset.getOriginalFileName(), asset.getType(), asset.getContentType(),
                    asset.getMediaStatus(), asset.getSourceType(), asset.getCapturedAt(), asset.getValidatedAt(), policy.attachable(asset),
                    reason == null, reason == null && policy.ineligibilityReason(asset, true) == null,
                    reason, url, thumbnail, url == null ? null : Instant.now().plusSeconds(storage.presignedUrlExpiresSeconds()), attachedExecutionIds);
        }).toList();
    }

    @Override
    public List<MissionChecklistEvidence> active(String missionId) {
        var links = evidence.findActiveByMissionId(missionId);
        if (links.stream().anyMatch(link -> !missionId.equals(link.getMissionId())
                || !missionId.equals(link.getMissionChecklistExecution().getMissionId())
                || !missionId.equals(link.getMediaAsset().getMissionId())))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        return links;
    }

    @Override
    public boolean readyForInspectorApproval(MissionChecklistExecution execution, List<MissionChecklistEvidence> links) {
        return execution.getExecutionStatus() == ChecklistExecutionStatus.COMPLETED
                && execution.getAssessmentStatus() == ChecklistAssessmentStatus.COMPLIANT
                && evidenceRequirementsSatisfied(execution,
                        links.stream().filter(MissionChecklistEvidence::isSelectedForCustomer).toList(), true);
    }

    @Override
    public boolean ready(MissionChecklistExecution execution, List<MissionChecklistEvidence> links, boolean finalApproval) {
        if (execution.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY)
            return execution.getUnableToVerifyReason() != null && !execution.getUnableToVerifyReason().isBlank();
        if (execution.getExecutionStatus() != ChecklistExecutionStatus.COMPLETED
                && (!finalApproval || execution.getAssessmentStatus() == ChecklistAssessmentStatus.NOT_ASSESSED)) return false;
        return evidenceRequirementsSatisfied(execution, links, finalApproval);
    }

    @Override
    public boolean evidenceRequirementsSatisfied(MissionChecklistExecution execution, List<MissionChecklistEvidence> links, boolean finalApproval) {
        var item = execution.getOrderChecklistItem();
        if (item.getEvidencePolicyVersion() == 0) return item.getMinimumEvidenceCount() == 0;
        if (item.getEvidencePolicyVersion() == 3) return v3Satisfied(item, execution, links, finalApproval);
        if (item.getEvidencePolicyVersion() == 1) {
            if (item.getMinimumEvidenceCount() != 1) return false;
        } else if (item.getEvidencePolicyVersion() != 2 || item.getMinimumEvidenceCount() < 1
                || item.getMinimumEvidenceCount() > 50 || item.getRequiredEvidenceType() == null) {
            return false;
        }
        RequiredEvidenceType requiredType = item.getEvidencePolicyVersion() == 1
                ? RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
        var applicable = links.stream().filter(e -> e.getDetachedAt() == null && execution.getId().equals(e.getMissionChecklistExecution().getId())).toList();
        long count = policy.eligibleDistinctCount(applicable, execution.getId(), requiredType, finalApproval);
        // The caller supplies selected links for inspector approval and all links for legacy approval.
        return count >= item.getMinimumEvidenceCount() && (!finalApproval || applicable.stream().allMatch(e ->
                policy.mediaTypeMatches(requiredType, e.getMediaAsset().getType())
                        && policy.ineligibilityReason(e.getMediaAsset(), true) == null));
    }

    /**
     * Policy V3 needs the requested images AND the requested videos. A pile of one type never stands in for the other, and at
     * final approval every selected asset must be eligible.
     */
    private boolean v3Satisfied(OrderChecklistItem item, MissionChecklistExecution execution, List<MissionChecklistEvidence> links, boolean finalApproval) {
        if (item.getMinimumImageCount() < 0 || item.getMinimumVideoCount() < 0
                || item.getMinimumImageCount() + item.getMinimumVideoCount() < 1
                || item.getMinimumEvidenceCount() != item.getMinimumImageCount() + item.getMinimumVideoCount()) return false;
        var applicable = links.stream().filter(e -> e.getDetachedAt() == null && execution.getId().equals(e.getMissionChecklistExecution().getId())).toList();
        long images = policy.eligibleDistinctCount(applicable, execution.getId(), RequiredEvidenceType.IMAGE, finalApproval);
        long videos = policy.eligibleDistinctCount(applicable, execution.getId(), RequiredEvidenceType.VIDEO, finalApproval);
        return images >= item.getMinimumImageCount() && videos >= item.getMinimumVideoCount()
                && (!finalApproval || applicable.stream().allMatch(e ->
                        policy.mediaTypeMatches(item.getRequiredEvidenceType(), e.getMediaAsset().getType())
                                && policy.ineligibilityReason(e.getMediaAsset(), true) == null));
    }

    @Override
    public String readinessFailure(MissionChecklistExecution execution, List<MissionChecklistEvidence> links, boolean finalApproval) {
        if (ready(execution, links, finalApproval)) return null;
        if (execution.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY)
            return "UNABLE_REASON_REQUIRED";
        if (execution.getExecutionStatus() != ChecklistExecutionStatus.COMPLETED) return "EXECUTION_NOT_COMPLETED";
        var item = execution.getOrderChecklistItem();
        if (item.getEvidencePolicyVersion() == 3) {
            long images = policy.eligibleDistinctCount(links, execution.getId(), RequiredEvidenceType.IMAGE, finalApproval);
            long videos = policy.eligibleDistinctCount(links, execution.getId(), RequiredEvidenceType.VIDEO, finalApproval);
            var reasons = new LinkedHashSet<String>();
            if (execution.getAssessmentStatus() == ChecklistAssessmentStatus.NOT_ASSESSED
                    && execution.getExecutionStatus() != ChecklistExecutionStatus.COMPLETED) reasons.add("ASSESSMENT_REQUIRED");
            links.stream().filter(link -> link.getDetachedAt() == null && execution.getId().equals(link.getMissionChecklistExecution().getId()))
                    .map(link -> policy.ineligibilityReason(link.getMediaAsset(), finalApproval)).filter(Objects::nonNull).forEach(reasons::add);
            if (images < item.getMinimumImageCount() || videos < item.getMinimumVideoCount()) reasons.add("INSUFFICIENT_EVIDENCE");
            return "Checklist item '" + item.getContent() + "' requires at least " + item.getMinimumImageCount() + " image(s) and "
                    + item.getMinimumVideoCount() + " video(s); current eligible counts are " + images + " image(s) and " + videos
                    + " video(s). Blockers: " + (reasons.isEmpty() ? "INSUFFICIENT_EVIDENCE" : String.join(", ", reasons));
        }
        if (item.getEvidencePolicyVersion() != 0 && item.getEvidencePolicyVersion() != 1 && item.getEvidencePolicyVersion() != 2) {
            return "Checklist item '" + item.getContent() + "' has unsupported evidence policy version " + item.getEvidencePolicyVersion() + ".";
        }
        var type = item.getEvidencePolicyVersion() == 1 ? RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
        if (item.getEvidencePolicyVersion() == 2 && type == null) {
            return "Checklist item '" + item.getContent() + "' has no supported required evidence type.";
        }
        int count = policy.eligibleDistinctCount(links, execution.getId(), type, finalApproval);
        var applicable = links.stream().filter(link -> link.getDetachedAt() == null
                && execution.getId().equals(link.getMissionChecklistExecution().getId())).toList();
        var reasons = new LinkedHashSet<String>();
        if (execution.getAssessmentStatus() == ChecklistAssessmentStatus.NOT_ASSESSED
                && execution.getExecutionStatus() != ChecklistExecutionStatus.COMPLETED) reasons.add("ASSESSMENT_REQUIRED");
        applicable.stream().map(link -> {
            if (!policy.mediaTypeMatches(type, link.getMediaAsset().getType())) return "EVIDENCE_TYPE_NOT_ELIGIBLE";
            return policy.ineligibilityReason(link.getMediaAsset(), finalApproval);
        }).filter(Objects::nonNull).forEach(reasons::add);
        if (count < item.getMinimumEvidenceCount()) reasons.add("INSUFFICIENT_EVIDENCE");
        String labels = reasons.isEmpty() ? "INSUFFICIENT_EVIDENCE" : String.join(", ", reasons);
        return "Checklist item '" + item.getContent() + "' requires at least " + item.getMinimumEvidenceCount()
                + " " + (type == null ? "unknown media type" : type.name()) + " evidence asset(s); current eligible count is "
                + count + ". Blockers: " + labels;
    }

    @Override
    public ChecklistExecutionResponse enrich(ChecklistExecutionResponse response, MissionChecklistExecution execution, List<MissionChecklistEvidence> links) {
        var applicable = links.stream().filter(e -> execution.getId().equals(e.getMissionChecklistExecution().getId()) && e.getDetachedAt() == null).toList();
        response.setEvidencePolicyVersion(execution.getOrderChecklistItem().getEvidencePolicyVersion());
        response.setMinimumEvidenceCount(execution.getOrderChecklistItem().getMinimumEvidenceCount());
        response.setRequiredEvidenceType(execution.getOrderChecklistItem().getEvidencePolicyVersion() == 1
                ? RequiredEvidenceType.IMAGE_OR_VIDEO : execution.getOrderChecklistItem().getRequiredEvidenceType());
        response.setEvidence(applicable.stream().map(this::toResponse).toList());
        response.setEligibleEvidenceCount(policy.eligibleDistinctCount(applicable, execution.getId(),
                response.getRequiredEvidenceType(), false));
        var enrichedItem = execution.getOrderChecklistItem();
        boolean v3 = enrichedItem.getEvidencePolicyVersion() == 3;
        if (v3) {
            response.setMinimumImageCount(enrichedItem.getMinimumImageCount());
            response.setMinimumVideoCount(enrichedItem.getMinimumVideoCount());
            response.setEligibleImageCount((int) policy.eligibleDistinctCount(applicable, execution.getId(), RequiredEvidenceType.IMAGE, false));
            response.setEligibleVideoCount((int) policy.eligibleDistinctCount(applicable, execution.getId(), RequiredEvidenceType.VIDEO, false));
            response.setEligibleEvidenceCount(response.getEligibleImageCount() + response.getEligibleVideoCount());
        }
        response.setEvidenceRequirementSatisfied(execution.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY
                || (v3 ? response.getEligibleImageCount() >= response.getMinimumImageCount()
                        && response.getEligibleVideoCount() >= response.getMinimumVideoCount()
                : response.getEligibleEvidenceCount() >= response.getMinimumEvidenceCount()));
        response.setEvidenceReady(ready(execution, links, false));
        response.setReadyForFinalApproval(readyForInspectorApproval(execution, links));
        var blockers = new LinkedHashSet<String>();
        if (!execution.getExecutionStatus().isTerminal()) blockers.add("EXECUTION_NOT_COMPLETED");
        if (!response.isEvidenceRequirementSatisfied()) {
            blockers.add("INSUFFICIENT_EVIDENCE");
            applicable.stream().map(link -> {
                if (!policy.mediaTypeMatches(response.getRequiredEvidenceType(), link.getMediaAsset().getType())) return "EVIDENCE_TYPE_NOT_ELIGIBLE";
                return policy.ineligibilityReason(link.getMediaAsset(), false);
            }).filter(Objects::nonNull).forEach(blockers::add);
        }
        if (execution.getExecutionStatus() == ChecklistExecutionStatus.UNABLE_TO_VERIFY && !response.isEvidenceReady()) blockers.add("UNABLE_REASON_REQUIRED");
        response.setBlockingReasons(List.copyOf(blockers)); return response;
    }

    private ChecklistEvidenceResponse toResponse(MissionChecklistEvidence link) {
        var response = mapper.toResponse(link); var asset = link.getMediaAsset();
        response.setDeliveryIdentity(DeliveryMediaQuantityPolicy.contentKey(asset));
        var item = link.getMissionChecklistExecution().getOrderChecklistItem();
        RequiredEvidenceType requiredType = item.getEvidencePolicyVersion() == 1
                ? RequiredEvidenceType.IMAGE_OR_VIDEO : item.getRequiredEvidenceType();
        String typeFailure = policy.mediaTypeMatches(requiredType, asset.getType()) ? null : "EVIDENCE_TYPE_NOT_ELIGIBLE";
        String operationalFailure = typeFailure != null ? typeFailure : policy.ineligibilityReason(asset, false);
        String finalFailure = typeFailure != null ? typeFailure : policy.ineligibilityReason(asset, true);
        response.setEligibleForOperationalReadiness(operationalFailure == null);
        response.setEligibleForFinalApproval(finalFailure == null);
        response.setIneligibilityReason(operationalFailure);
        response.setPreviewUrl(preview(asset));
        response.setThumbnailUrl(derivatives.thumbnailUrl(asset));
        if (response.getPreviewUrl() != null) response.setUrlExpiresAt(Instant.now().plusSeconds(storage.presignedUrlExpiresSeconds()));
        return response;
    }
    private String preview(MediaAsset asset) {
        // Never sign upload-pending/nonvalidated objects for evidence previews.
        if (asset.getStorageStatus() != com.ondemandmonitoring.media.enums.MediaStorageStatus.AVAILABLE || asset.getValidatedAt() == null || asset.getMediaStatus() == null
                || !Set.of(MediaStatus.PENDING_MANAGER_APPROVAL, MediaStatus.AVAILABLE, MediaStatus.REJECTED).contains(asset.getMediaStatus())) return null;
        return derivatives.previewUrl(asset);
    }
    private Mission mission(String id, boolean lock) {
        return (lock ? missions.findByIdForUpdate(id) : missions.findById(id)).orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
    }
    private MissionChecklistExecution execution(Mission mission, String id) {
        return validateExecution(mission, executions.findById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.CHECKLIST_EXECUTION_NOT_FOUND)));
    }
    private MissionChecklistExecution validateExecution(Mission mission, MissionChecklistExecution execution) {
        if (!mission.getId().equals(execution.getMissionId())) throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_PARENT_MISMATCH);
        MissionRuntimeGate.requireFinalizedStructure(mission);
        if (!ChecklistAssignmentIntegrity.matches(mission, execution))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        if (!mission.getOrder().getId().equals(execution.getOrderId()) || execution.getOrderChecklistItem() == null
                || !mission.getOrder().getId().equals(execution.getOrderChecklistItem().getOrder().getId()))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_INTEGRITY_INVALID);
        return execution;
    }
    private boolean requireEditableSelection(String missionId) {
        if (!authorization.canSelectCustomerEvidence(missionId)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (publishedEvidence.existsByMediaAsset_Mission_Id(missionId))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED, "Published customer evidence cannot be changed");
        var result = results.findByMissionId(missionId);
        if (result.isEmpty() || result.get().getApprovalStatus() == MissionResultApprovalStatus.DRAFT
                || result.get().getApprovalStatus() == MissionResultApprovalStatus.REJECTED) return false;
        if (result.get().getApprovalStatus() == MissionResultApprovalStatus.APPROVED && result.get().isInspectorConfirmed())
            return true;
        throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED);
    }
    private void editable(String missionId) {
        if (results.findByMissionId(missionId).map(r -> r.getApprovalStatus() == MissionResultApprovalStatus.APPROVED
                || r.getApprovalStatus() == MissionResultApprovalStatus.PENDING_MANAGER_APPROVAL).orElse(false))
            throw new ApiException(ErrorCode.CHECKLIST_EXECUTION_LOCKED);
    }
    private void version(MissionChecklistExecution execution, Long expected) {
        if (expected == null || expected < 0 || !Objects.equals(expected, execution.getVersion())) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    }
    private void touch(MissionChecklistExecution execution) {
        touch(execution, true);
    }
    private void touch(MissionChecklistExecution execution, boolean invalidateAssessment) {
        if (invalidateAssessment) {
            execution.setAssessmentStatus(ChecklistAssessmentStatus.NOT_ASSESSED);
            execution.setAssessmentNote(null);
            execution.setAssessedBy(null);
            execution.setAssessedAt(null);
        }
        execution.setUpdatedAt(Instant.now()); execution.setLastModifiedBy(currentUser.getCurrentUserId()); executions.saveAndFlush(execution);
    }
    private void seedCrossMissionSelections(Mission mission, Set<String> targetChecklistItemIds, Set<String> unique) {
        if (mission.getInspectionCorrection() != null && mission.getInspectionCorrection().getMission() != null) {
            Mission source = mission.getInspectionCorrection().getMission();
            Set<String> excludedItems = executions.findOrderedByMissionId(mission.getId()).stream()
                    .map(MissionChecklistExecution::getOrderChecklistItemId)
                    .collect(java.util.stream.Collectors.toSet());
            excludedItems.addAll(targetChecklistItemIds);
            for (var sibling : active(source.getId())) {
                if (sibling.isSelectedForCustomer()
                        && !excludedItems.contains(sibling.getMissionChecklistExecution().getOrderChecklistItemId())) {
                    unique.add(DeliveryMediaQuantityPolicy.contentKey(sibling.getMediaAsset()));
                }
            }
            addResolvedSupplementKeys(source.getId(), mission.getId(), excludedItems, unique);
            return;
        }
        addResolvedSupplementKeys(mission.getId(), mission.getId(), Set.of(), unique);
    }

    private void addResolvedSupplementKeys(String sourceMissionId, String currentMissionId, Set<String> excludedItems,
            Set<String> unique) {
        if (correctionRepository == null) return;
        for (var correction : correctionRepository.findByMission_IdOrderByRequestedAtDescIdDesc(sourceMissionId)) {
            if (correction.getStatus() != com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus.RESOLVED) continue;
            var child = correction.getSupplementalMission();
            if (child == null || currentMissionId.equals(child.getId())) continue;
            for (var link : active(child.getId())) {
                if (link.isSelectedForCustomer()
                        && !excludedItems.contains(link.getMissionChecklistExecution().getOrderChecklistItemId())) {
                    unique.add(DeliveryMediaQuantityPolicy.contentKey(link.getMediaAsset()));
                }
            }
        }
    }

    private String trimmed(String value) {
        if (value == null) return null;
        if (value.length() > 1000) throw new ApiException(ErrorCode.INVALID_REQUEST);
        return value.isBlank() ? null : value.strip();
    }
}
