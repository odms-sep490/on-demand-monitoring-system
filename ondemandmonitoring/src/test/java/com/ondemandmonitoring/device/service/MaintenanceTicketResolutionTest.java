package com.ondemandmonitoring.device.service;

import com.ondemandmonitoring.device.domain.*;
import com.ondemandmonitoring.device.dto.request.ResolveMaintenanceTicketRequest;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.device.maintenance.enums.MaintenanceWorkflowStage;
import com.ondemandmonitoring.device.repository.*;
import com.ondemandmonitoring.device.service.impl.MaintenanceTicketService;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.service.*;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MaintenanceTicketResolutionTest {
    final MaintenanceTicketRepository tickets = mock(MaintenanceTicketRepository.class);
    final DeviceRepository devices = mock(DeviceRepository.class);
    final IMaintenanceAuthorizationService authorization = mock(IMaintenanceAuthorizationService.class);
    final AuthenticatedUserResolver users = mock(AuthenticatedUserResolver.class);
    final MaintenanceTicketService service = new MaintenanceTicketService(tickets, devices,
            mock(IStaffDirectoryService.class), authorization);
    MaintenanceTicket ticket;
    Device device;
    User technical;

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(service, "currentUser", users);
        technical = new User(); technical.setId("technical");
        when(users.getCurrentUser()).thenReturn(technical);
        when(authorization.canResolveTicket("ticket")).thenReturn(true);
        device = new Device(); device.setId("device"); device.setStatus(DeviceStatus.MAINTENANCE);
        ticket = new MaintenanceTicket(); ticket.setId("ticket"); ticket.setDevice(device);
        ticket.setStatus("IN_PROGRESS"); ticket.setWorkflowStage(MaintenanceWorkflowStage.IN_MAINTENANCE);
        when(tickets.findByIdForUpdate("ticket")).thenReturn(Optional.of(ticket));
        when(tickets.findById("ticket")).thenReturn(Optional.of(ticket));
        when(devices.findByIdForUpdate("device")).thenReturn(Optional.of(device));
        when(tickets.saveAndFlush(ticket)).thenReturn(ticket);
    }

    @Test void technicalRestoresUnassignedDeviceWithoutManagerOrReport() {
        var result = service.resolveTicket("ticket", new ResolveMaintenanceTicketRequest("Fixed motor", DeviceStatus.AVAILABLE));
        assertThat(device.getStatus()).isEqualTo(DeviceStatus.AVAILABLE);
        assertThat(ticket.getAssignedStaff()).isSameAs(technical);
        assertThat(ticket.getWorkflowStage()).isEqualTo(MaintenanceWorkflowStage.COMPLETED);
        assertThat(result.getStatus()).isEqualTo("RESOLVED");
        assertThat(ticket.getResolvedAt()).isNotNull();
    }

    @Test void continuingMaintenanceKeepsTicketOpen() {
        service.resolveTicket("ticket", new ResolveMaintenanceTicketRequest("Waiting for motor", DeviceStatus.MAINTENANCE));
        assertThat(ticket.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(ticket.getResolvedAt()).isNull();
        assertThat(device.getStatus()).isEqualTo(DeviceStatus.MAINTENANCE);
    }

    @Test void cannotOverwriteAnotherTechniciansTicket() {
        User other = new User(); other.setId("other"); ticket.setAssignedStaff(other);
        assertThatThrownBy(() -> service.resolveTicket("ticket", new ResolveMaintenanceTicketRequest("Fixed", DeviceStatus.AVAILABLE)))
                .isInstanceOf(com.ondemandmonitoring.common.exception.ApiException.class);
        verify(devices, never()).save(any());
    }

    @Test void otherBlockingTicketsPreventRestore() {
        when(tickets.existsBlockingTicketForDevice("device", "ticket")).thenReturn(true);
        assertThatThrownBy(() -> service.resolveTicket("ticket", new ResolveMaintenanceTicketRequest("Fixed", DeviceStatus.AVAILABLE)))
                .isInstanceOf(com.ondemandmonitoring.common.exception.ApiException.class);
    }

    @Test void blankNotesAndFlightStatusesAreRejected() {
        assertThatThrownBy(() -> service.resolveTicket("ticket", new ResolveMaintenanceTicketRequest(" ", DeviceStatus.AVAILABLE)))
                .isInstanceOf(com.ondemandmonitoring.common.exception.ApiException.class);
        assertThatThrownBy(() -> service.resolveTicket("ticket", new ResolveMaintenanceTicketRequest("Fixed", DeviceStatus.IN_MISSION)))
                .isInstanceOf(com.ondemandmonitoring.common.exception.ApiException.class);
    }
}
