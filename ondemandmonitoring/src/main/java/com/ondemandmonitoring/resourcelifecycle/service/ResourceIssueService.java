package com.ondemandmonitoring.resourcelifecycle.service;

import com.ondemandmonitoring.devicecheck.domain.PersistedPostDeviceCheckItem;
import com.ondemandmonitoring.devicecheck.domain.PersistedPreDeviceCheckItem;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckItemStatus;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckStatus;
import com.ondemandmonitoring.devicecheck.enums.PreDeviceCheckStatus;
import com.ondemandmonitoring.devicecheck.enums.PreDeviceItemStatus;
import com.ondemandmonitoring.devicecheck.repository.PersistedPostDeviceCheckRepository;
import com.ondemandmonitoring.devicecheck.repository.PersistedPreDeviceCheckRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.domain.MissionStaffAssignment;
import com.ondemandmonitoring.mission.enums.MissionStaffAssignmentStatus;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.DeviceReplacementRequestResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.FailedDeviceCheckResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.ResourceIssuesResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.StaffDeclineResponse;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.repository.UserRepository;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read model for the manager's follow-up lists: declines, failed drone checks and replacement requests. */
@Service
@RequiredArgsConstructor
public class ResourceIssueService {

    private final MissionStaffAssignmentRepository assignments;
    private final PersistedPreDeviceCheckRepository preChecks;
    private final PersistedPostDeviceCheckRepository postChecks;
    private final MissionDeviceAssignmentRepository deviceAssignments;
    private final UserRepository users;

    @Transactional(readOnly = true)
    public ResourceIssuesResponse list() {
        return new ResourceIssuesResponse(staffDeclines(), failedDeviceChecks(), deviceReplacementRequests());
    }

    private List<StaffDeclineResponse> staffDeclines() {
        // One decline rejects every pending role the person holds on the mission: count it once.
        var unique = new LinkedHashMap<String, StaffDeclineResponse>();
        for (MissionStaffAssignment row : assignments.findByResponseStatus(MissionStaffAssignmentStatus.REJECTED)) {
            var staff = row.getStaff();
            Mission mission = row.getMission();
            String name = staff.getFullName() != null ? staff.getFullName() : staff.getEmail();
            unique.putIfAbsent(mission.getId() + "|" + staff.getId() + "|" + row.getRespondedAt(),
                    new StaffDeclineResponse(row.getId(), staff.getId(), name, mission.getId(),
                            mission.getMissionCode(), row.getDeclineReason(), row.getRespondedAt()));
        }
        return unique.values().stream()
                .sorted(Comparator.comparing(StaffDeclineResponse::declinedAt, newestFirst()))
                .toList();
    }

    private List<FailedDeviceCheckResponse> failedDeviceChecks() {
        Stream<FailedDeviceCheckResponse> pre = preChecks.findByStatus(PreDeviceCheckStatus.FAILED).stream()
                .map(run -> failedCheck(run.getId(), "PRE", run.getMission(), run.getMissionDeviceAssignment(),
                        run.getFailedChecks(), run.getTotalChecks(),
                        run.getItems().stream().filter(item -> item.getStatus() == PreDeviceItemStatus.FAILED)
                                .map(PersistedPreDeviceCheckItem::getCheckName).toList(),
                        run.getCompletedAt() != null ? run.getCompletedAt() : run.getStartedAt()));
        Stream<FailedDeviceCheckResponse> post = postChecks.findByStatus(DeviceCheckStatus.FAILED).stream()
                .map(run -> failedCheck(run.getId(), "POST", run.getMission(), run.getMissionDeviceAssignment(),
                        run.getFailedChecks(), run.getTotalChecks(),
                        run.getItems().stream().filter(item -> item.getStatus() == DeviceCheckItemStatus.FAILED)
                                .map(PersistedPostDeviceCheckItem::getCheckName).toList(),
                        run.getCompletedAt() != null ? run.getCompletedAt() : run.getStartedAt()));
        return Stream.concat(pre, post)
                .sorted(Comparator.comparing(FailedDeviceCheckResponse::checkedAt, newestFirst()))
                .toList();
    }

    private List<DeviceReplacementRequestResponse> deviceReplacementRequests() {
        List<MissionDeviceAssignment> rows = deviceAssignments.findAllReplacementRequests();
        Map<String, String> requesters = users.findAllById(rows.stream()
                        .map(MissionDeviceAssignment::getReplacementRequestedBy)
                        .filter(Objects::nonNull).distinct().toList())
                .stream()
                .collect(Collectors.toMap(User::getId, ResourceIssueService::displayName));
        return rows.stream().map(row -> {
            var device = row.getDevice();
            var replacement = row.getReplacementAssignment();
            Mission mission = row.getMission();
            return new DeviceReplacementRequestResponse(row.getId(), device.getId(), device.getName(),
                    mission.getId(), mission.getMissionCode(), requesters.get(row.getReplacementRequestedBy()),
                    row.getReplacementRequestReason(), replacementState(row),
                    replacement == null ? null : replacement.getDevice().getName(),
                    row.getReplacementRequestedAt());
        }).toList();
    }

    private static String replacementState(MissionDeviceAssignment row) {
        if (row.getReleasedAt() != null) {
            // Both replacement paths mark the old row: by linking the new one or by its release reason.
            boolean replaced = row.getReplacementAssignment() != null
                    || (row.getReleaseReason() != null && row.getReleaseReason().startsWith("Replaced by"));
            return replaced ? "REPLACED" : "CLOSED";
        }
        boolean missionOver = Set.of(MissionStatus.COMPLETED, MissionStatus.FAILED, MissionStatus.CANCELLED)
                .contains(row.getMission().getStatus());
        return missionOver ? "CLOSED" : "PENDING";
    }

    private static String displayName(User user) {
        return user.getFullName() != null ? user.getFullName() : user.getEmail();
    }

    private static FailedDeviceCheckResponse failedCheck(String id, String phase, Mission mission,
            MissionDeviceAssignment assignment, int failed, int total, List<String> items, Instant checkedAt) {
        var device = assignment == null ? null : assignment.getDevice();
        return new FailedDeviceCheckResponse(id, phase,
                device == null ? null : device.getId(), device == null ? null : device.getName(),
                mission.getId(), mission.getMissionCode(), failed, total, items, checkedAt);
    }

    private static Comparator<Instant> newestFirst() {
        return Comparator.nullsLast(Comparator.reverseOrder());
    }
}
