package com.ondemandmonitoring.resourcelifecycle.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.devicecheck.repository.PersistedPostDeviceCheckRepository;
import com.ondemandmonitoring.devicecheck.repository.PersistedPreDeviceCheckRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.user.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResourceIssueServiceTest {

    private final MissionDeviceAssignmentRepository deviceAssignments = mock(MissionDeviceAssignmentRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ResourceIssueService service = new ResourceIssueService(
            mock(MissionStaffAssignmentRepository.class), mock(PersistedPreDeviceCheckRepository.class),
            mock(PersistedPostDeviceCheckRepository.class), deviceAssignments, users);

    @Test
    void reportsWhetherEachReplacementRequestIsPendingReplacedOrClosed() {
        MissionDeviceAssignment waiting = request(MissionStatus.READY);
        MissionDeviceAssignment swapped = request(MissionStatus.READY);
        swapped.setReleasedAt(Instant.now());
        swapped.setReleaseReason("Replaced by device assignment drone-2");
        MissionDeviceAssignment over = request(MissionStatus.CANCELLED);
        when(deviceAssignments.findAllReplacementRequests()).thenReturn(List.of(waiting, swapped, over));
        when(users.findAllById(any())).thenReturn(List.of());

        assertThat(service.list().deviceReplacementRequests())
                .extracting(row -> row.state())
                .containsExactly("PENDING", "REPLACED", "CLOSED");
    }

    private static MissionDeviceAssignment request(MissionStatus status) {
        Mission mission = mock(Mission.class);
        when(mission.getStatus()).thenReturn(status);
        Device device = mock(Device.class);
        return MissionDeviceAssignment.builder()
                .mission(mission)
                .device(device)
                .replacementRequestedAt(Instant.now())
                .replacementRequestReason("Motor failed")
                .build();
    }
}
