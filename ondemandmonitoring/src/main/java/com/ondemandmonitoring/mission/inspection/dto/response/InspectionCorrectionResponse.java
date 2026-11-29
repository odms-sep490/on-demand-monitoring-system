package com.ondemandmonitoring.mission.inspection.dto.response;

import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus;
import java.time.Instant;
import java.util.List;

public record InspectionCorrectionResponse(
    String id,
    String missionId,
    long version,
    InspectionCorrectionStatus status,
    com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode mode,
    String reviewToken,
    String requestedBy,
    Instant requestedAt,
    Instant resolvedAt,
    String supplementalMissionId,
    String supplementalMissionCode,
    String supplementalMissionStatus,
    List<Item> items,
    List<Event> events,
    List<String> replacementMediaIds) {
  public record Item(
      String executionId,
      String orderChecklistItemId,
      String content,
      long requestedExecutionVersion,
      String reason,
      List<String> mediaIds,
      ReplacementProgress replacement) {}

  public record ReplacementProgress(int requiredImages, int requiredVideos,
      int attachedImages, int attachedVideos, boolean rejectedFilesDetached, boolean ready) {}

  public record Event(String action, String actor, Instant occurredAt, String note) {}
}
