package com.ondemandmonitoring.mission.mapper;

import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionPlan;
import com.ondemandmonitoring.mission.dto.response.MissionPlanResponse;
import com.ondemandmonitoring.mission.dto.response.MissionResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring", uses = {MissionMapperHelper.class, MissionPlanMapper.class})
public interface MissionMapper {

    @Mapping(source = "inspectionCorrection.id", target = "inspectionCorrectionId")
    @Mapping(source = "inspectionCorrection.mission.id", target = "inspectionSourceMissionId")
    @Mapping(source = "order.id", target = "orderId")
    @Mapping(source = "replacesMissionId", target = "replacesMissionId")
    @Mapping(source = "order.orderCode", target = "orderCode")
    @Mapping(source = "order.orderStatus", target = "orderStatus")
    @Mapping(source = "order.title", target = "orderTitle")
    @Mapping(source = "order.preferredDateFrom", target = "orderPreferredDateFrom")
    @Mapping(source = "order.preferredDateTo", target = "orderPreferredDateTo")
    @Mapping(source = "order.preferredTime.name", target = "orderPreferredTimeName")
    @Mapping(source = "order.preferredTime.id", target = "orderPreferredTimeId")
    @Mapping(source = "order.preferredTime.startTime", target = "orderPreferredTimeStart")
    @Mapping(source = "order.preferredTime.endTime", target = "orderPreferredTimeEnd")
    @Mapping(source = "order.service.name", target = "serviceName")
    @Mapping(source = "order.customer.fullName", target = "customerName")
    @Mapping(source = "order.description", target = "description")
    @Mapping(source = "order.address", target = "address")
    @Mapping(source = "order.altitudeM", target = "altitudeM")
    @Mapping(source = "order.rejectReason", target = "rejectionReason")
    @Mapping(source = "flightPermit.reusedFromMissionId", target = "flightPermitReusedFromMissionId")
    @Mapping(source = "flightPermit.replacementRequired", target = "flightPermitReplacementRequired")
    @Mapping(source = "flightPermit.status", target = "flightPermitStatus", defaultValue = "PENDING")
    @Mapping(source = "flightPermit.updatedAt", target = "flightPermitUpdatedAt")
    @Mapping(source = "flightPermit.note", target = "flightPermitNote")
    @Mapping(source = "flightPermit.fileName", target = "flightPermitFileName")
    @Mapping(source = "flightPermit.contentType", target = "flightPermitContentType")
    @Mapping(source = "flightPermit.dataUrl", target = "flightPermitDataUrl")
    @Mapping(source = "flightPermit.resourceHoldUntil", target = "flightPermitResourceHoldUntil")
    @Mapping(source = "flightPermit.resourcesReleasedAt", target = "flightPermitResourcesReleasedAt")
    @Mapping(source = ".", target = "latitude", qualifiedByName = "missionLatitude")
    @Mapping(source = ".", target = "longitude", qualifiedByName = "missionLongitude")
    @Mapping(source = ".", target = "radiusM", qualifiedByName = "missionRadiusM")
    @Mapping(source = ".", target = "coverageArea", qualifiedByName = "missionCoverageArea")
    @Mapping(source = ".", target = "mediaType", qualifiedByName = "missionMediaType")
    @Mapping(source = ".", target = "mediaSummary", qualifiedByName = "missionMediaSummary")
    // One method-local lookup supplies all resource fields; no application cache.
    @Mapping(target = "deviceId", ignore = true)
    @Mapping(target = "deviceCode", ignore = true)
    @Mapping(target = "deviceName", ignore = true)
    @Mapping(target = "deviceSerialNumber", ignore = true)
    @Mapping(target = "deviceStatus", ignore = true)
    @Mapping(target = "deviceModelCode", ignore = true)
    @Mapping(target = "deviceModelName", ignore = true)
    @Mapping(target = "deviceManufacturer", ignore = true)
    @Mapping(target = "devicePayload", ignore = true)
    @Mapping(target = "staffId", ignore = true)
    @Mapping(target = "operatorId", ignore = true)
    @Mapping(source = ".", target = "staffAssignments", qualifiedByName = "missionStaffAssignments")
    @Mapping(source = ".", target = "deviceAssignments", qualifiedByName = "missionDeviceAssignments")
    @Mapping(source = ".", target = "plan", qualifiedByName = "missionPlan")
    @Mapping(target = "controlHandoverAt", ignore = true)
    @Mapping(source = "cockpitUsageStartedAt", target = "cockpitUsageStartedAt")
    @Mapping(source = "cockpitUsageEndedAt", target = "cockpitUsageEndedAt")
    MissionResponse toResponse(Mission mission);

    @Mapping(target = "estimatedRemainingBatteryPercent", source = ".", qualifiedByName = "planRemainingBattery")
    @Mapping(target = "waypoints", source = "waypoints", qualifiedByName = "planSortedWaypoints")
    MissionPlanResponse toPlanResponse(MissionPlan plan);
}
