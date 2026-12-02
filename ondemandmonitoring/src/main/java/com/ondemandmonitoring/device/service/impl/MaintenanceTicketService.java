package com.ondemandmonitoring.device.service.impl;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.device.repository.DeviceRepository;
import com.ondemandmonitoring.device.domain.MaintenanceTicket;
import com.ondemandmonitoring.device.dto.request.AssignMaintenanceStaffRequest;
import com.ondemandmonitoring.device.dto.request.ResolveMaintenanceTicketRequest;
import com.ondemandmonitoring.device.dto.response.MaintenanceTicketResponse;
import com.ondemandmonitoring.device.repository.MaintenanceTicketRepository;
import com.ondemandmonitoring.device.service.IMaintenanceTicketService;
import com.ondemandmonitoring.device.service.IMaintenanceAuthorizationService;
import com.ondemandmonitoring.resourcelifecycle.service.MaintenanceLifecycleService;
import com.ondemandmonitoring.user.service.IStaffDirectoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import com.ondemandmonitoring.user.domain.User;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor(onConstructor_ = @Autowired)
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class MaintenanceTicketService implements IMaintenanceTicketService {

    MaintenanceTicketRepository maintenanceTicketRepository;
    DeviceRepository deviceRepository;
    IStaffDirectoryService staffDirectory;
    IMaintenanceAuthorizationService authorization;

    @NonFinal
    @Autowired(required = false)
    MaintenanceLifecycleService maintenanceLifecycleService;

    @NonFinal
    @Autowired
    com.ondemandmonitoring.user.service.AuthenticatedUserResolver currentUser;

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN','STAFF')")
    public List<MaintenanceTicketResponse> getAllTickets(String status, String deviceId, String staffId) {
        List<MaintenanceTicket> tickets = maintenanceTicketRepository.findAll();
        return tickets.stream()
                .filter(t -> authorization.canViewTicket(t.getId()))
                .filter(t -> status == null || status.isBlank() || t.getStatus().equalsIgnoreCase(status))
                .filter(t -> deviceId == null || deviceId.isBlank()
                        || (t.getDevice() != null && t.getDevice().getId().equals(deviceId)))
                .filter(t -> staffId == null || staffId.isBlank()
                        || (t.getAssignedStaff() != null
                                && t.getAssignedStaff().getId().equals(staffId)))
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("@maintenanceAuthorizationService.canViewTicket(#id)")
    public MaintenanceTicketResponse getTicketById(String id) {
        MaintenanceTicket ticket = maintenanceTicketRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Maintenance ticket not found: " + id));
        return mapToResponse(ticket);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public MaintenanceTicketResponse assignStaff(String id, AssignMaintenanceStaffRequest request) {
        MaintenanceTicket ticket = maintenanceTicketRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Maintenance ticket not found: " + id));

        // Direct assignment bypassed the handover, certification check and technician claim.
        throw new ApiException(HttpStatus.CONFLICT,
                "Direct staff assignment is disabled. Send ticket " + ticket.getTicketCode()
                        + " through the maintenance handover so a qualified Technical can claim it.");
    }

    @Override
    @Transactional
    @PreAuthorize("@maintenanceAuthorizationService.canResolveTicket(#id)")
    public MaintenanceTicketResponse resolveTicket(String id, ResolveMaintenanceTicketRequest request) {
        MaintenanceTicket ticket = maintenanceTicketRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Maintenance ticket not found: " + id));
        User actor = currentUser.getCurrentUser();
        if (!authorization.canResolveTicket(id) || (ticket.getAssignedStaff() != null
                && !actor.getId().equals(ticket.getAssignedStaff().getId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only the responsible technician may update this ticket");
        }
        if (!"OPEN".equalsIgnoreCase(ticket.getStatus()) && !"IN_PROGRESS".equalsIgnoreCase(ticket.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "Maintenance ticket is already completed");
        }
        if (request.getResolutionNotes() == null || request.getResolutionNotes().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Resolution notes are required");
        }
        DeviceStatus target = request.getNewDeviceStatus() == null ? DeviceStatus.AVAILABLE : request.getNewDeviceStatus();
        if (!java.util.Set.of(DeviceStatus.AVAILABLE, DeviceStatus.IDLE_CHARGING, DeviceStatus.MAINTENANCE).contains(target)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Choose Available, Charging or Maintenance");
        }
        if (ticket.getDevice() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "Maintenance ticket has no device");
        }
        Device device = deviceRepository.findByIdForUpdate(ticket.getDevice().getId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Device not found"));
        if (!java.util.Set.of(DeviceStatus.MAINTENANCE, DeviceStatus.OUT_OF_SERVICE, DeviceStatus.OFFLINE,
                DeviceStatus.AVAILABLE, DeviceStatus.CHARGING, DeviceStatus.IDLE_CHARGING).contains(device.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "Device is reserved or in an active flight workflow");
        }
        boolean completed = target != DeviceStatus.MAINTENANCE;
        if (completed && maintenanceTicketRepository.existsBlockingTicketForDevice(device.getId(), id)) {
            throw new ApiException(HttpStatus.CONFLICT, "Device still has another open maintenance ticket");
        }
        if (completed && maintenanceLifecycleService != null) {
            maintenanceLifecycleService.completeFromTicket(id, request.getResolutionNotes().trim());
            if (maintenanceLifecycleService.hasBlockingCycleForDevice(device.getId())) {
                throw new ApiException(HttpStatus.CONFLICT, "Device still has another open maintenance cycle");
            }
        }
        Instant now = Instant.now();
        ticket.setAssignedStaff(actor);
        ticket.setResolutionNotes(request.getResolutionNotes().trim());
        ticket.setStatus(completed ? "RESOLVED" : "IN_PROGRESS");
        ticket.setResolvedAt(completed ? now : null);
        ticket.setWorkflowStage(completed
                ? com.ondemandmonitoring.device.maintenance.enums.MaintenanceWorkflowStage.COMPLETED
                : com.ondemandmonitoring.device.maintenance.enums.MaintenanceWorkflowStage.IN_MAINTENANCE);
        ticket.setWorkflowUpdatedAt(now);
        device.setStatus(target);
        deviceRepository.save(device);
        return mapToResponse(maintenanceTicketRepository.saveAndFlush(ticket));
    }

    private MaintenanceTicketResponse mapToResponse(MaintenanceTicket ticket) {
        return MaintenanceTicketResponse.builder()
                .id(ticket.getId())
                .ticketCode(ticket.getTicketCode())
                .deviceId(ticket.getDevice() != null ? ticket.getDevice().getId() : null)
                .deviceCode(ticket.getDevice() != null ? ticket.getDevice().getSerialNumber() : null)
                .assignedStaffId(
                        ticket.getAssignedStaff() != null ? ticket.getAssignedStaff().getId() : null)
                .assignedStaffName(
                        ticket.getAssignedStaff() != null ? ticket.getAssignedStaff().getFullName() : null)
                .reportedBy(ticket.getReportedBy())
                .issueType(ticket.getIssueType())
                .severity(ticket.getSeverity())
                .description(ticket.getDescription())
                .status(ticket.getStatus())
                .resolutionNotes(ticket.getResolutionNotes())
                .openedAt(ticket.getOpenedAt())
                .resolvedAt(ticket.getResolvedAt())
                .closedAt(ticket.getClosedAt())
                .workflowStage(effectiveStage(ticket))
                .build();
    }

    /** Mirrors MaintenanceTransitionPolicy.effectiveStage for tickets created before the workflow existed. */
    private static String effectiveStage(MaintenanceTicket ticket) {
        if (ticket.getWorkflowStage() != null) return ticket.getWorkflowStage().name();
        return "CLOSED".equalsIgnoreCase(ticket.getStatus()) ? "COMPLETED" : "DRAFT_HANDOVER";
    }
}

