package com.ondemandmonitoring.mission.service;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.devicecheck.domain.PersistedPostDeviceCheck;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckStatus;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.enums.ExecutionPlanStatus;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Current lifecycle assertions, independent of the legacy READY/PENDING_REVIEW fixtures. */
class PostflightCompletionRegressionTest {
    MissionServiceTest fixture;
    Mission mission;
    MissionDeviceAssignment assignment;
    Device device;
    Map<String, InspectionResult> results;

    @BeforeEach void prepare() {
        fixture = new MissionServiceTest(); fixture.setUp();
        var order = new Order(); order.setId("order");
        order.getExecutionPlan().setStatus(ExecutionPlanStatus.FINALIZED);
        order.getExecutionPlan().setRevision(1);
        mission = new Mission(); mission.setId("mission"); mission.setOrder(order);
        mission.setStatus(MissionStatus.IN_PROGRESS);
        device = new Device(); device.setId("device"); device.setStatus(DeviceStatus.RETURNING);
        assignment = new MissionDeviceAssignment(); assignment.setId("assignment");
        assignment.setMission(mission); assignment.setDevice(device); assignment.setDeviceRole(DeviceRole.MAIN);
        assignment.setIsCurrent(true); assignment.setStatus(MissionDeviceAssignmentStatus.POSTFLIGHT_CHECKING);
        when(fixture.missionRepository.findById("mission")).thenReturn(Optional.of(mission));
        when(fixture.missionDeviceAssignmentRepository.findByMissionIdAndDeviceIdAndIsCurrentTrue("mission", "device"))
                .thenReturn(Optional.of(assignment));
        when(fixture.missionDeviceAssignmentRepository.findAllByMissionIdAndIsCurrentTrueOrderByCreatedAtDesc("mission"))
                .thenReturn(List.of(assignment));
        when(fixture.missionRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        results = new HashMap<>();
        for (String key : List.of("a1", "a2", "p1", "p2", "e1", "e2", "e3", "e4", "d1"))
            results.put(key, InspectionResult.PASS);
    }

    void save(DeviceStatus status) {
        fixture.missionService.recordPostFlightInspection("mission", "device", status, "QA", results, null);
    }

    @Test void passCompletesDeviceOperationsButPreservesInspectorAcceptanceStep() {
        save(DeviceStatus.AVAILABLE);
        assertEquals(DeviceStatus.AVAILABLE, device.getStatus());
        assertEquals(MissionDeviceAssignmentStatus.COMPLETED, assignment.getStatus());
        assertEquals(MissionStatus.IN_PROGRESS, mission.getStatus());
        assertNotNull(mission.getActualEndAt()); assertNull(assignment.getReleasedAt());
        verify(fixture.persistedPostDeviceCheckService).recordInspection("mission", "device", results, null);
        verify(fixture.maintenanceTicketRepository, never()).save(any());
        verifyNoInteractions(fixture.missionResultService);
    }

    @Test void failedCheckRequiresMaintenanceAndPersistsInspectionOnce() {
        results.put("p1", InspectionResult.FAIL); save(DeviceStatus.MAINTENANCE);
        assertEquals(DeviceStatus.MAINTENANCE, device.getStatus());
        verify(fixture.persistedPostDeviceCheckService, times(1)).recordInspection("mission", "device", results, null);
        assertNotNull(mission.getActualEndAt());
    }

    @Test void retryAfterCommittedPostflightIsIdempotent() {
        assignment.setStatus(MissionDeviceAssignmentStatus.COMPLETED);
        mission.setActualEndAt(Instant.now()); var finishedAt = mission.getActualEndAt();
        var run = new PersistedPostDeviceCheck(); run.setMissionDeviceAssignment(assignment);
        run.setStatus(DeviceCheckStatus.PASSED);
        when(fixture.postDeviceCheckRepository.findByMissionIdOrderByCreatedAtDesc("mission")).thenReturn(List.of(run));
        save(DeviceStatus.AVAILABLE); save(DeviceStatus.AVAILABLE);
        assertEquals(finishedAt, mission.getActualEndAt());
        verifyNoInteractions(fixture.persistedPostDeviceCheckService);
        verify(fixture.deviceRepository, never()).save(any());
        verify(fixture.maintenanceTicketRepository, never()).save(any());
    }

    @Test void incompleteInspectionCannotChangeDeviceState() {
        results.remove("d1"); assertThrows(ApiException.class, () -> save(DeviceStatus.AVAILABLE));
        verifyNoInteractions(fixture.persistedPostDeviceCheckService);
        verify(fixture.deviceRepository, never()).save(any());
    }

    @Test void failedInspectionCannotRestoreAvailableStatus() {
        results.put("p1", InspectionResult.FAIL);
        assertThrows(ApiException.class, () -> save(DeviceStatus.AVAILABLE));
        assertEquals(DeviceStatus.RETURNING, device.getStatus());
        verify(fixture.deviceRepository, never()).save(any());
    }

    @Test void unassignedDeviceCannotBeInspected() {
        assertThrows(ApiException.class, () -> fixture.missionService.recordPostFlightInspection(
                "mission", "unassigned", DeviceStatus.AVAILABLE, "QA", results, null));
        verify(fixture.deviceRepository, never()).save(any());
    }
}
