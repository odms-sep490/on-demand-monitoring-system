package com.ondemandmonitoring.mission.dto.response;

import com.ondemandmonitoring.mission.enums.MediaType;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.enums.FlightPermitStatus;
import com.ondemandmonitoring.order.enums.OrderStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.experimental.FieldDefaults;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Getter
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class MissionResponse {

    @Schema(description = "Unique identifier of the mission", example = "550e8400-e29b-41d4-a716-446655440000")
    String id;
    String inspectionCorrectionId;
    String inspectionSourceMissionId;

    @Schema(description = "Unique code of the mission", example = "MS-2026-0001")
    String missionCode;

    @Schema(description = "Mission lifecycle status", example = "PLANNING")
    MissionStatus status;

    com.ondemandmonitoring.mission.enums.MissionPurpose purpose;

    String resultRevisionCaseId;

    String flightPermitReusedFromMissionId;
    boolean flightPermitReplacementRequired;
    FlightPermitStatus flightPermitStatus;
    Instant flightPermitUpdatedAt;
    String flightPermitNote;
    String flightPermitFileName;
    String flightPermitContentType;
    String flightPermitDataUrl;
    Instant flightPermitResourceHoldUntil;
    Instant flightPermitResourcesReleasedAt;
    com.ondemandmonitoring.mission.enums.MissionRescheduleReason lastRescheduleReason;
    String lastRescheduleNote;
    Instant lastRescheduledAt;
    Long scheduleRevision;

    @Schema(description = "ID of the associated order", example = "123e4567-e89b-12d3-a456-426614174000")
    String orderId;

    String orderCode;

    OrderStatus orderStatus;

    // Persisted relation only; no sibling detail lookup or inherited runtime history.
    String replacesMissionId;


    LocalDate orderPreferredDateFrom;

    LocalDate orderPreferredDateTo;

    java.time.LocalTime orderPreferredTimeStart;
    java.time.LocalTime orderPreferredTimeEnd;

    String serviceName;

    String customerName;

    String managerName;

    String managerEmail;

    String managerPhone;

    String description;

    String address;

    Double latitude;

    Double longitude;

    Double radiusM;

    Map<String, Object> coverageArea;

    @lombok.Setter
    List<MissionMonitoringObjectResponse> monitoringObjects;

    public record MissionMonitoringObjectResponse(
            String id,
            String name,
            String typeCode,
            Map<String, Object> geometry,
            int checklistCount,
            int imageCount,
            int videoCount,
            String description,
            Integer estimatedHeightM,
            List<String> referencePhotoUrls
    ) {
        public MissionMonitoringObjectResponse(
                String id,
                String name,
                String typeCode,
                Map<String, Object> geometry,
                int checklistCount,
                int imageCount,
                int videoCount) {
            this(id, name, typeCode, geometry, checklistCount, imageCount, videoCount, null, null, List.of());
        }
    }

    Double altitudeM;

    String deviceId;

    String deviceCode;

    String deviceName;

    String deviceSerialNumber;

    String deviceStatus;

    String deviceModelCode;

    String deviceModelName;

    String deviceManufacturer;

    String devicePayload;

    String staffId;

    String operatorId;

    List<MissionStaffAssignmentResponse> staffAssignments;

    @lombok.Setter
    boolean declinedAssignmentHistory;

    List<MissionDeviceAssignmentResponse> deviceAssignments;

    MissionPlanResponse plan;

    @Schema(description = "Scheduled start timestamp")
    Instant planningFinalizedAt;
    Instant scheduledStartAt;

    @Schema(description = "Scheduled end timestamp")
    Instant scheduledEndAt;

    @Schema(description = "Actual start timestamp")
    Instant actualStartAt;

    Instant cockpitUsageStartedAt;
    Instant cockpitUsageEndedAt;

    @lombok.Setter
    @Schema(description = "Most recent confirmed control handover timestamp")
    Instant controlHandoverAt;

    @Schema(description = "Actual end timestamp")
    Instant actualEndAt;

    @Schema(description = "Reason for mission failure, if any")
    String failureReason;

    @Schema(description = "Timestamp when the operator requested mission failure during flight")
    Instant failureRequestedAt;

    String rejectionReason;

    MediaType mediaType;

    String mediaSummary;

    @Schema(description = "Creation timestamp")
    Instant createdAt;

    @Schema(description = "Last update timestamp")
    Instant updatedAt;
}
