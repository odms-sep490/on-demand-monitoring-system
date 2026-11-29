package com.ondemandmonitoring.mission.inspection.service.impl;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.mission.domain.MissionChecklistEvidence;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrectionItem;
import com.ondemandmonitoring.mission.inspection.domain.InspectionRejectionSnapshot;
import com.ondemandmonitoring.mission.inspection.dto.response.InspectionCorrectionResponse.ReplacementProgress;
import com.ondemandmonitoring.mission.service.impl.ChecklistEvidencePolicy;
import com.ondemandmonitoring.order.enums.RequiredEvidenceType;
import java.util.*;

/** Pure rules shared by the resubmit boundary and the read model. */
public final class InspectionReplacementPolicy {
  private InspectionReplacementPolicy() {}

  public static InspectionRejectionSnapshot snapshot(String executionId, String reason, List<String> ids,
      List<MissionChecklistEvidence> links, boolean selectionRequired) {
    if (selectionRequired && ids.isEmpty()) throw new ApiException(ErrorCode.INVALID_REQUEST,
        "Select the failed images/videos for each checklist requiring evidence replacement");
    var files = new ArrayList<InspectionRejectionSnapshot.File>();
    for (var id : new TreeSet<>(ids)) {
      var asset = links.stream().filter(link -> link.getDetachedAt() == null
          && executionId.equals(link.getMissionChecklistExecution().getId())
          && id.equals(link.getMediaAsset().getId())).map(MissionChecklistEvidence::getMediaAsset)
          .findFirst().orElseThrow(() -> new ApiException(ErrorCode.EVIDENCE_NOT_FOUND));
      if (!Set.of("IMAGE", "VIDEO").contains(asset.getType() == null ? "" : asset.getType()))
        throw new ApiException(ErrorCode.INVALID_REQUEST, "Unsupported failed evidence type");
      files.add(new InspectionRejectionSnapshot.File(id, asset.getType(), asset.getChecksumSha256()));
    }
    return new InspectionRejectionSnapshot(reason.trim(), List.copyOf(files));
  }

  public static ReplacementProgress progress(InspectionCorrectionItem item, List<MissionChecklistEvidence> links,
      Set<String> newUploadIds, ChecklistEvidencePolicy eligibility) {
    var snapshot = item.getRejectionSnapshot();
    if (snapshot == null || snapshot.files().isEmpty()) return new ReplacementProgress(0, 0, 0, 0, false, false);
    int requiredImages = (int) snapshot.files().stream().filter(f -> "IMAGE".equals(f.mediaType())).count();
    int requiredVideos = snapshot.files().size() - requiredImages;
    var rejectedIds = new HashSet<String>(); var rejectedHashes = new HashSet<String>();
    snapshot.files().forEach(f -> { rejectedIds.add(f.mediaId());
      if (f.checksumSha256() != null && !f.checksumSha256().isBlank()) rejectedHashes.add(f.checksumSha256().toLowerCase(Locale.ROOT)); });
    var active = links.stream().filter(l -> l.getDetachedAt() == null
        && item.getExecution().getId().equals(l.getMissionChecklistExecution().getId())).toList();
    boolean detached = active.stream().noneMatch(l -> rejectedIds.contains(l.getMediaAsset().getId())
        || (l.getMediaAsset().getChecksumSha256() != null
            && rejectedHashes.contains(l.getMediaAsset().getChecksumSha256().toLowerCase(Locale.ROOT))));
    var replacements = active.stream().filter(l -> newUploadIds.contains(l.getMediaAsset().getId()))
        .filter(l -> !rejectedIds.contains(l.getMediaAsset().getId()))
        .filter(l -> l.getMediaAsset().getChecksumSha256() == null
            || !rejectedHashes.contains(l.getMediaAsset().getChecksumSha256().toLowerCase(Locale.ROOT))).toList();
    int images = eligibility.eligibleDistinctCount(replacements, item.getExecution().getId(), RequiredEvidenceType.IMAGE, false);
    int videos = eligibility.eligibleDistinctCount(replacements, item.getExecution().getId(), RequiredEvidenceType.VIDEO, false);
    return new ReplacementProgress(requiredImages, requiredVideos, images, videos, detached,
        detached && images >= requiredImages && videos >= requiredVideos);
  }
}
