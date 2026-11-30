package com.ondemandmonitoring.device.service;

import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.repository.*;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.DroneHealthResponse;
import com.ondemandmonitoring.resourcelifecycle.entity.ResourceMaintenanceCycleEntity;
import com.ondemandmonitoring.resourcelifecycle.repository.*;
import com.ondemandmonitoring.resourcelifecycle.service.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DirectMaintenanceCycleTest {
    @Test void directCompletionCheckpointsUsageWithoutInventingInspection() {
        var devices = mock(DeviceRepository.class);
        var cycles = mock(ResourceMaintenanceCycleRepository.class);
        var healthService = mock(DroneHealthService.class);
        var users = mock(AuthenticatedUserResolver.class);
        var audit = mock(ResourceAuditService.class);
        var service = new MaintenanceLifecycleService(devices, mock(MaintenanceTicketRepository.class),
                mock(ResourcePolicyRepository.class), cycles, healthService, mock(ResourceAlertService.class),
                audit, mock(LifecycleJsonHelper.class), users);
        var cycle = new ResourceMaintenanceCycleEntity();
        cycle.setId(UUID.randomUUID()); cycle.setDeviceId("device");
        var device = new Device();
        var health = mock(DroneHealthResponse.class);
        when(cycles.findByTicketId("ticket")).thenReturn(Optional.of(cycle));
        when(devices.findById("device")).thenReturn(Optional.of(device));
        when(healthService.evaluateDevice(device, null)).thenReturn(health);
        when(health.lifetimeActualSeconds()).thenReturn(7200L);
        when(health.lifetimeCycles()).thenReturn(8L);
        when(users.getCurrentUserId()).thenReturn("technical");
        service.completeFromTicket("ticket", "Đã thay cánh quạt");
        assertThat(cycle.getCheckpointAt()).isNotNull();
        assertThat(cycle.getCheckpointSeconds()).isEqualTo(7200L);
        assertThat(cycle.getCheckpointCycles()).isEqualTo(8L);
        assertThat(cycle.getCompletedBy()).isEqualTo("technical");
        assertThat(cycle.getInspectionPassed()).isNull();
        assertThat(cycle.getInspectedBy()).isNull();
        verify(cycles).saveAndFlush(cycle);
        service.completeFromTicket("ticket", "Repeat");
        verify(cycles, times(1)).saveAndFlush(cycle);
    }
}
