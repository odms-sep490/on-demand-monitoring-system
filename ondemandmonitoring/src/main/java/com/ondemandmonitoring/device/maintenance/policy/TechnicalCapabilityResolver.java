package com.ondemandmonitoring.device.maintenance.policy;

import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.domain.MaintenanceTicket;
import com.ondemandmonitoring.device.maintenance.dto.MaintenanceWorkflowDtos.ActorSummary;
import com.ondemandmonitoring.device.maintenance.dto.MaintenanceWorkflowDtos.QualifiedTechnicalOption;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.repository.UserRepository;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves real domain qualifications for maintenance actors without conflating
 * Technical capability with every generic STAFF account.
 *
 * Active staff qualify through their office maintenance assignment.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TechnicalCapabilityResolver {

    private static final List<MissionStatus> CUSTODY_MISSION_STATUSES = List.of(
            MissionStatus.PENDING_CONFIRMATION,
            MissionStatus.READY,
            MissionStatus.IN_PROGRESS,
            MissionStatus.AWAITING_REVIEW,
            MissionStatus.PENDING_REVIEW,
            MissionStatus.COMPLETED);

    private final MissionDeviceAssignmentRepository deviceAssignmentRepository;
    private final MissionStaffAssignmentRepository staffAssignmentRepository;
    private final UserRepository userRepository;

    public boolean isQualifiedTechnical(User user) {
        if (user == null || !Boolean.TRUE.equals(user.getIsActive()) || user.getRole() == null) {
            return false;
        }
        if (user.getRole().getCode() != RoleCode.STAFF) {
            return false;
        }
        return user.isOfficeMaintenance();
    }

    public boolean isEligibleReceivingManager(User user) {
        if (user == null || !Boolean.TRUE.equals(user.getIsActive()) || user.getRole() == null) {
            return false;
        }
        RoleCode role = user.getRole().getCode();
        return role == RoleCode.MANAGER || role == RoleCode.ADMIN;
    }

    /**
     * Checks whether the actor currently holds custody of the drone or has management authority
     * to hand it over directly to Technical (without needing Manager pre-approval).
     */
    public boolean canActAsCustodian(User actor, Device device, MaintenanceTicket ticket) {
        if (actor == null || !Boolean.TRUE.equals(actor.getIsActive()) || actor.getRole() == null) {
            return false;
        }
        RoleCode role = actor.getRole().getCode();
        if (role == RoleCode.MANAGER || role == RoleCode.ADMIN) {
            return true;
        }
        if (role != RoleCode.STAFF) {
            return false;
        }
        if (ticket != null) {
            if (ticket.getHandedOverBy() != null && actor.getId().equals(ticket.getHandedOverBy().getId())) {
                return true;
            }
            if (actor.getId().equals(ticket.getReportedBy())) {
                return true;
            }
        }
        if (device == null) {
            return false;
        }
        List<MissionDeviceAssignment> assignments = deviceAssignmentRepository
                .findCurrentByDeviceIdAndMissionStatusIn(device.getId(), CUSTODY_MISSION_STATUSES);
        for (MissionDeviceAssignment assignment : assignments) {
            if (assignment.getMission() == null) {
                continue;
            }
            boolean assignedToMission = staffAssignmentRepository
                    .existsByMissionIdAndStaffIdAndIsCurrentTrueAndReleasedAtIsNull(
                            assignment.getMission().getId(),
                            actor.getId());
            if (assignedToMission) {
                return true;
            }
        }
        return false;
    }

    public List<QualifiedTechnicalOption> listQualifiedTechnicals() {
        List<User> staffUsers = userRepository.findAllByRole_CodeAndIsActiveTrueOrderByFullNameAsc(RoleCode.STAFF);
        List<QualifiedTechnicalOption> options = new ArrayList<>();
        for (User user : staffUsers) {
            if (user.isOfficeMaintenance()) {
                options.add(new QualifiedTechnicalOption(
                        user.getId(),
                        user.getFullName(),
                        user.getEmail(),
                        "OFFICE_MAINTENANCE"));
            }
        }
        return options;
    }

    public List<ActorSummary> listReceivingManagers() {
        List<ActorSummary> managers = new ArrayList<>();
        for (User user : userRepository.findAllByRole_CodeAndIsActiveTrueOrderByFullNameAsc(RoleCode.MANAGER)) {
            managers.add(toActorSummary(user));
        }
        for (User user : userRepository.findAllByRole_CodeAndIsActiveTrueOrderByFullNameAsc(RoleCode.ADMIN)) {
            managers.add(toActorSummary(user));
        }
        return managers;
    }

    public static ActorSummary toActorSummary(User user) {
        if (user == null) {
            return null;
        }
        String role = user.getRole() != null && user.getRole().getCode() != null
                ? user.getRole().getCode().name()
                : null;
        return new ActorSummary(user.getId(), user.getFullName(), user.getEmail(), role);
    }
}
