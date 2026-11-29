package com.ondemandmonitoring.mission.dto.response;

import java.time.Instant;

/** Current actionable work, shared by the manager mission list and notification feed. */
public record ManagerMissionActionResponse(String id, Kind kind, String missionId, String orderId,
    String reference, String sourceMissionId, String revisionCaseId, String correctionId, Instant occurredAt) {
  public enum Kind { CUSTOMER_REVISION, REWORK_PLANNING, INSPECTION_FLIGHT_PLANNING }
}
