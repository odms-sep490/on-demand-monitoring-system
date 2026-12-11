package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.device.repository.DeviceRepository;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.domain.MissionStaffAssignment;
import com.ondemandmonitoring.mission.dto.request.MissionCancelRequest;
import com.ondemandmonitoring.mission.dto.response.MissionCancellationResponse;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import com.ondemandmonitoring.mission.service.IMissionCancellationService;
import com.ondemandmonitoring.mission.service.IResourceReservationService;
import com.ondemandmonitoring.order.enums.*;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.userschedule.domain.UserSchedule;
import com.ondemandmonitoring.userschedule.enums.UserScheduleStatus;
import com.ondemandmonitoring.userschedule.enums.UserScheduleType;
import com.ondemandmonitoring.userschedule.repository.UserScheduleRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('MANAGER','ADMIN') or @missionAuthorizationService.canCancelMission(#missionId)")
public class MissionCancellationServiceImpl implements IMissionCancellationService {
    private static final String RELEASE_REASON = "MISSION_CANCELLED";

    private final OrderRepository orders;
    private final MissionRepository missions;
    private final MissionResultRepository results;
    private final AuthenticatedUserResolver actor;
    @Autowired(required = false)
    private IMissionAuthorizationService authorization;
    @Autowired(required = false)
    private ChecklistAssignmentStatusSync checklistAssignmentStatusSync;
    @Autowired(required = false)
    private IResourceReservationService resources;
    @Autowired(required = false)
    private MissionStaffAssignmentRepository staffAssignments;
    @Autowired(required = false)
    private MissionDeviceAssignmentRepository deviceAssignments;
    @Autowired(required = false)
    private DeviceRepository devices;
    @Autowired(required = false)
    private UserScheduleRepository userSchedules;

    @Override
    @Transactional
    public MissionCancellationResponse cancel(String missionId, MissionCancelRequest request) {
        boolean manager = authorization == null || authorization.canManageMissions();
        if (request == null || (request.expectedPlanRevision() != null && request.expectedPlanRevision() < 0)
                || request.reason() == null || request.reason().isBlank() || request.reason().length() > 1000)
            throw new ApiException(ErrorCode.INVALID_REQUEST);

        String orderId = missions.findOrderIdByMissionId(missionId)
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        var order = orders.findByIdForUpdate(orderId).or(() -> orders.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var mission = missions.findByIdForUpdate(missionId).or(() -> missions.findById(missionId))
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        if (!manager && (authorization == null || !authorization.canCancelMission(missionId)))
            throw new ApiException(ErrorCode.MISSION_CANCELLATION_NOT_ALLOWED);
        // Older operator clients only send the reason. Resolve their revision under the order lock;
        // clients that send a revision still get the stale-plan guard.
        long expectedPlanRevision = request.expectedPlanRevision() == null
                ? order.getExecutionPlan().getRevision() : request.expectedPlanRevision();
        MissionCancellationGuard.requireAllowed(orderId, order, mission, expectedPlanRevision, results, missions);

        Instant cancelledAt = Instant.now();
        releaseMissionResources(missionId, cancelledAt);

        mission.setStatus(MissionStatus.CANCELLED);
        mission.setCancellationAt(cancelledAt); mission.setCancelledBy(actor.getCurrentUserId());
        mission.setCancellationReason(request.reason().strip());
        order.getExecutionPlan().setRevision(order.getExecutionPlan().getRevision() + 1);

        missions.saveAndFlush(mission); orders.saveAndFlush(order);

        if (checklistAssignmentStatusSync != null) checklistAssignmentStatusSync.syncForMission(mission);
        
        return new MissionCancellationResponse(missionId, mission.getStatus(), order.getExecutionPlan().getRevision(),
                mission.getCancellationAt(), mission.getCancelledBy(), mission.getCancellationReason());
    }

    private void releaseMissionResources(String missionId, Instant cancelledAt) {
        if (resources != null) {
            resources.release(missionId, RELEASE_REASON);
        }
        if (deviceAssignments != null) {
            List<MissionDeviceAssignment> assignedDevices = deviceAssignments.findByMissionId(missionId);
            for (MissionDeviceAssignment assignment : assignedDevices) {
                if (!Boolean.TRUE.equals(assignment.getIsCurrent()) || assignment.getReleasedAt() != null) {
                    continue;
                }
                Device device = assignment.getDevice();
                if (device != null && device.getStatus() == DeviceStatus.RESERVED && devices != null) {
                    device.setStatus(DeviceStatus.AVAILABLE);
                    devices.save(device);
                }
                assignment.setReleasedAt(cancelledAt);
                assignment.setReleaseReason(RELEASE_REASON);
            }
            if (!assignedDevices.isEmpty()) {
                deviceAssignments.saveAll(assignedDevices);
            }
        }
        if (staffAssignments != null) {
            List<MissionStaffAssignment> assignedStaff = staffAssignments.findByMissionId(missionId);
            for (MissionStaffAssignment assignment : assignedStaff) {
                if (!Boolean.TRUE.equals(assignment.getIsCurrent()) || assignment.getReleasedAt() != null) {
                    continue;
                }
                if (assignment.getRespondedAt() == null) {
                    assignment.setRespondedAt(cancelledAt);
                }
                assignment.setReleasedAt(cancelledAt);
                assignment.setReleaseReason(RELEASE_REASON);
            }
            if (!assignedStaff.isEmpty()) {
                staffAssignments.saveAll(assignedStaff);
            }
        }
        if (userSchedules != null) {
            List<UserSchedule> schedules = userSchedules.findByReferenceId(missionId);
            for (UserSchedule schedule : schedules) {
                if (schedule.getScheduleType() == UserScheduleType.MISSION
                        && schedule.getStatus() != UserScheduleStatus.COMPLETED
                        && schedule.getStatus() != UserScheduleStatus.CANCELLED) {
                    schedule.setStatus(UserScheduleStatus.CANCELLED);
                }
            }
            if (!schedules.isEmpty()) {
                userSchedules.saveAll(schedules);
            }
        }
    }
}
