package com.ondemandmonitoring.mission.inspection.domain;

import java.util.List;

/** Server-captured file identities at the time the Inspector returns a checklist. */
public record InspectionRejectionSnapshot(String reason, List<File> files) {
  public record File(String mediaId, String mediaType, String checksumSha256) {}
  public record Entry(String executionId, InspectionRejectionSnapshot rejection) {}
}
