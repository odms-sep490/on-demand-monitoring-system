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
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.FailedDeviceCheckResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.ResourceIssuesResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.StaffDeclineResponse;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read model for the manager's follow-up lists: declined assignments and failed drone checks. */
@Service
@RequiredArgsConstructor
public class ResourceIssueService {

    private final MissionStaffAssignmentRepository assignments;
    private final PersistedPreDeviceCheckRepository preChecks;
    private final PersistedPostDeviceCheckRepository postChecks;

    @Transactional(readOnly = true)
    public ResourceIssuesResponse list() {
        return new ResourceIssuesResponse(staffDeclines(), failedDeviceChecks());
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
