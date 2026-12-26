package com.ondemandmonitoring.mission.service;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.devicecheck.domain.PersistedPostDeviceCheck;
import com.ondemandmonitoring.devicecheck.domain.PersistedPreDeviceCheck;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.device.repository.DeviceRepository;
import com.ondemandmonitoring.device.repository.MaintenanceTicketRepository;
import com.ondemandmonitoring.devicecheck.repository.PersistedPostDeviceCheckRepository;
import com.ondemandmonitoring.devicecheck.repository.PersistedPreDeviceCheckRepository;
import com.ondemandmonitoring.devicecheck.service.IPreDeviceCheckCompletionService;
import com.ondemandmonitoring.devicecheck.service.IPersistedPostDeviceCheckService;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.domain.MissionStaffAssignment;
import com.ondemandmonitoring.mission.dto.request.AssignDeviceRequest;
import com.ondemandmonitoring.mission.dto.request.AssignStaffRequest;
import com.ondemandmonitoring.mission.dto.request.ReplaceDeviceRequest;
import com.ondemandmonitoring.mission.dto.response.MissionResponse;
import com.ondemandmonitoring.mission.enums.MissionStaffRole;
import com.ondemandmonitoring.mission.enums.FlightPermitStatus;
import com.ondemandmonitoring.flightpermit.domain.FlightPermit;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.enums.MissionStaffAssignmentStatus;
import com.ondemandmonitoring.mission.enums.MissionDeviceAssignmentStatus;
import com.ondemandmonitoring.mission.mapper.MissionMapper;
import com.ondemandmonitoring.mission.repository.ControlHandoverRepository;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionPlanRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.mission.repository.ResourceTimeLockRepository;
import com.ondemandmonitoring.mission.service.impl.MissionService;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.finance.repository.InvoiceRepository;
import com.ondemandmonitoring.finance.service.IMissionPaymentEligibilityService;
import com.ondemandmonitoring.role.domain.Role;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.service.IStaffDirectoryService;
import com.ondemandmonitoring.userschedule.repository.UserScheduleRepository;
import com.ondemandmonitoring.userschedule.domain.UserSchedule;
import com.ondemandmonitoring.userschedule.enums.UserScheduleStatus;
import com.ondemandmonitoring.userschedule.enums.UserScheduleType;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import com.ondemandmonitoring.weather.domain.MissionWeatherCheck;
import com.ondemandmonitoring.weather.repository.MissionWeatherCheckRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MissionServiceTest {

    MissionRepository missionRepository;
    DeviceRepository deviceRepository;
    MissionMapper missionMapper;

    MissionPlanRepository missionPlanRepository;
    ControlHandoverRepository controlHandoverRepository;
    PersistedPostDeviceCheckRepository postDeviceCheckRepository;
    PersistedPreDeviceCheckRepository preDeviceCheckRepository;
    MaintenanceTicketRepository maintenanceTicketRepository;
    OrderRepository orderRepository;
    InvoiceRepository invoiceRepository;
    IMissionPaymentEligibilityService missionPaymentEligibilityService;
    IMissionResultService missionResultService;
    IPreDeviceCheckCompletionService preDeviceCheckCompletionService;
    IPersistedPostDeviceCheckService persistedPostDeviceCheckService;
    IStaffDirectoryService staffDirectory;
    AuthenticatedUserResolver authenticatedUserResolver;
    UserScheduleRepository userScheduleRepository;
    MissionDeviceAssignmentRepository missionDeviceAssignmentRepository;
    MissionStaffAssignmentRepository missionStaffAssignmentRepository;
    ResourceTimeLockRepository resourceTimeLockRepository;
    MissionWeatherCheckRepository missionWeatherCheckRepository;

    com.ondemandmonitoring.flightpermit.service.IFlightPermitService flightPermitService;
    MissionService missionService;

    @BeforeEach
    void setUp() {
        missionRepository = mock(MissionRepository.class);
        deviceRepository = mock(DeviceRepository.class);
        missionMapper = mock(MissionMapper.class);
        missionPlanRepository = mock(MissionPlanRepository.class);
        controlHandoverRepository = mock(ControlHandoverRepository.class);
        postDeviceCheckRepository = mock(PersistedPostDeviceCheckRepository.class);
        preDeviceCheckRepository = mock(PersistedPreDeviceCheckRepository.class);
        maintenanceTicketRepository = mock(MaintenanceTicketRepository.class);
        orderRepository = mock(OrderRepository.class);
        invoiceRepository = mock(InvoiceRepository.class);
        missionPaymentEligibilityService = mock(IMissionPaymentEligibilityService.class);
        staffDirectory = mock(IStaffDirectoryService.class);
        authenticatedUserResolver = mock(AuthenticatedUserResolver.class);
        userScheduleRepository = mock(UserScheduleRepository.class);
        missionDeviceAssignmentRepository = mock(MissionDeviceAssignmentRepository.class);
        missionStaffAssignmentRepository = mock(MissionStaffAssignmentRepository.class);
        resourceTimeLockRepository = mock(ResourceTimeLockRepository.class);
        missionWeatherCheckRepository = mock(MissionWeatherCheckRepository.class);
        missionResultService = mock(IMissionResultService.class);
        preDeviceCheckCompletionService = mock(IPreDeviceCheckCompletionService.class);
        persistedPostDeviceCheckService = mock(IPersistedPostDeviceCheckService.class);

        flightPermitService = mock(com.ondemandmonitoring.flightpermit.service.IFlightPermitService.class);
        missionService = new MissionService(
                missionRepository,
                    mock(com.ondemandmonitoring.missiontemplate.repository.MissionTemplateRepository.class),
                    mock(com.ondemandmonitoring.missiontemplate.repository.MissionTemplateItemRepository.class),
                deviceRepository,
                missionMapper,
                missionPlanRepository,
                controlHandoverRepository,
                postDeviceCheckRepository,
                orderRepository,
                invoiceRepository,
                missionPaymentEligibilityService,
                missionResultService,
                preDeviceCheckCompletionService,
                persistedPostDeviceCheckService,
                staffDirectory,
                authenticatedUserResolver,
                userScheduleRepository,
                missionDeviceAssignmentRepository,
                missionStaffAssignmentRepository,
                resourceTimeLockRepository,
                mock(com.ondemandmonitoring.mission.service.IMissionChecklistExecutionService.class),
                mock(com.ondemandmonitoring.mission.service.impl.MissionPlanningActivationService.class),
                mock(com.ondemandmonitoring.mission.service.IMissionChecklistAssignmentService.class),
                new com.ondemandmonitoring.mission.service.impl.ResourceReservationServiceImpl(
                        mock(org.springframework.jdbc.core.JdbcTemplate.class), resourceTimeLockRepository, userScheduleRepository, authenticatedUserResolver),
                mock(com.ondemandmonitoring.device.repository.DeviceTelemetryRepository.class),
                mock(com.ondemandmonitoring.delivery.service.IDeliveryWorkflowService.class),
                mock(com.ondemandmonitoring.mission.service.impl.ChecklistAssignmentStatusSync.class),
                mock(com.ondemandmonitoring.order.repository.OrderChecklistItemRepository.class),
                flightPermitService,
                mock(com.ondemandmonitoring.mission.repository.MissionChecklistExecutionRepository.class));
        ReflectionTestUtils.setField(
                missionService, "missionWeatherCheckRepository", missionWeatherCheckRepository);
        ReflectionTestUtils.setField(
                missionService, "preDeviceCheckRepository", preDeviceCheckRepository);

        when(missionRepository.findByIdForUpdate(anyString())).thenAnswer(call -> missionRepository.findById(call.getArgument(0)));
        lenient().when(missionRepository.findOrderIdByMissionId(anyString()))
                .thenReturn(Optional.of("unit-order"));
        when(orderRepository.findByIdForUpdate("unit-order")).thenReturn(Optional.of(new com.ondemandmonitoring.order.domain.Order()));

        when(missionMapper.toResponse(any())).thenAnswer(inv -> {
            Mission m = inv.getArgument(0);
            if (m == null)
                return null;
            return MissionResponse.builder()
                    .id(m.getId())
                    .missionCode(m.getMissionCode())
                    .status(m.getStatus())
                    .actualStartAt(m.getActualStartAt())
                    .actualEndAt(m.getActualEndAt())
                    .build();
        });

    }

    @Test
    void creationDoesNotTreatUnrelatedDatabaseFailureAsDuplicate() {
        var request = MissionCreationServiceTest.request("order-1", java.util.UUID.randomUUID().toString(), 0);
        var failure = new org.springframework.dao.DataAccessResourceFailureException("Database unavailable");
        when(orderRepository.findByIdForUpdate("order-1")).thenThrow(failure);
        assertThatThrownBy(() -> missionService.createMission("order-1", request)).isSameAs(failure);
        verifyNoInteractions(missionRepository);
    }

    @Test
    void missionAndDeviceOperationsRejectOrderIdentityWithoutLookingUpChildren() {
        assertThatThrownBy(() -> missionService.findById("order-1"))
                .isInstanceOf(com.ondemandmonitoring.common.exception.ApiException.class);
        verify(missionRepository, never()).findAllByOrderIdOrderByScheduledStartAtAscIdAsc(anyString());
        verifyNoInteractions(missionDeviceAssignmentRepository, missionStaffAssignmentRepository);
    }

    @Test
    void depositConfirmationOpensResourceConfirmationForEveryMissionOfOrder() {
        Mission first = buildMission("deposit-ready-1", MissionStatus.PLANNING);
        Mission second = buildMission("deposit-ready-2", MissionStatus.PLANNING);
        second.setOrder(first.getOrder());
        String orderId = first.getOrder().getId();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(first.getOrder()));
        when(invoiceRepository.findByOrderId(orderId)).thenReturn(Optional.of(new com.ondemandmonitoring.finance.domain.Invoice()));
        when(missionRepository.findAllByOrderIdForUpdateOrderById(orderId)).thenReturn(List.of(first, second));
        when(missionRepository.saveAllAndFlush(anyList())).thenAnswer(call -> call.getArgument(0));
        when(missionPaymentEligibilityService.isMissionExecutionEligible(any())).thenReturn(true);

        List<MissionResponse> result = missionService.transitionToPendingConfirmation(orderId);

        assertThat(result).extracting(MissionResponse::getStatus)
                .containsExactly(MissionStatus.PENDING_CONFIRMATION, MissionStatus.PENDING_CONFIRMATION);
        verify(missionRepository).saveAllAndFlush(List.of(first, second));
    }

    @Test
    void activationDoesNotRegressMissionsThatAreAlreadyReady() {
        Mission first = buildMission("payment-atomic-1", MissionStatus.PLANNING);
        Mission second = buildMission("payment-atomic-2", MissionStatus.READY);
        second.setOrder(first.getOrder());
        String orderId = first.getOrder().getId();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(first.getOrder()));
        when(invoiceRepository.findByOrderId(orderId)).thenReturn(Optional.of(new com.ondemandmonitoring.finance.domain.Invoice()));
        when(missionRepository.findAllByOrderIdForUpdateOrderById(orderId)).thenReturn(List.of(first, second));
        when(missionPaymentEligibilityService.isMissionExecutionEligible(any())).thenReturn(true);

        missionService.transitionToPendingConfirmation(orderId);

        assertThat(first.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
        assertThat(second.getStatus()).isEqualTo(MissionStatus.READY);
        verify(missionRepository).saveAllAndFlush(List.of(first, second));
    }

    @Test
    void transitionUsesCentralEligibilityPolicyForPlanningMissions() {
        Mission first = buildMission("payment-assignment-1", MissionStatus.PLANNING);
        Mission second = buildMission("payment-assignment-2", MissionStatus.PLANNING);
        second.setOrder(first.getOrder());
        String orderId = first.getOrder().getId();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(first.getOrder()));
        when(invoiceRepository.findByOrderId(orderId)).thenReturn(Optional.of(new com.ondemandmonitoring.finance.domain.Invoice()));
        when(missionRepository.findAllByOrderIdForUpdateOrderById(orderId)).thenReturn(List.of(first, second));
        when(missionRepository.saveAllAndFlush(anyList())).thenAnswer(call -> call.getArgument(0));
        when(missionPaymentEligibilityService.isMissionExecutionEligible(any())).thenReturn(true);

        List<MissionResponse> result = missionService.transitionToPendingConfirmation(orderId);

        assertThat(result).extracting(MissionResponse::getStatus)
                .containsExactly(MissionStatus.PENDING_CONFIRMATION, MissionStatus.PENDING_CONFIRMATION);
        verify(missionPaymentEligibilityService, never()).isResourceAssignmentReady(any());
        verify(missionRepository).saveAllAndFlush(List.of(first, second));
    }

    @Test
    void activationRetryLeavesAdvancedAndCancelledMissionsUntouched() {
        Mission confirming = buildMission("payment-retry-confirming", MissionStatus.PENDING_CONFIRMATION);
        Mission completed = buildMission("payment-retry-completed", MissionStatus.COMPLETED);
        Mission cancelled = buildMission("payment-retry-cancelled", MissionStatus.CANCELLED);
        completed.setOrder(confirming.getOrder());
        cancelled.setOrder(confirming.getOrder());
        String orderId = confirming.getOrder().getId();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(confirming.getOrder()));
        when(invoiceRepository.findByOrderId(orderId)).thenReturn(Optional.of(new com.ondemandmonitoring.finance.domain.Invoice()));
        when(missionRepository.findAllByOrderIdForUpdateOrderById(orderId))
                .thenReturn(List.of(confirming, completed, cancelled));
        when(missionRepository.saveAllAndFlush(anyList())).thenAnswer(call -> call.getArgument(0));
        when(missionPaymentEligibilityService.isMissionExecutionEligible(any())).thenReturn(true);

        missionService.transitionToPendingConfirmation(orderId);

        assertThat(confirming.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
        assertThat(completed.getStatus()).isEqualTo(MissionStatus.COMPLETED);
        assertThat(cancelled.getStatus()).isEqualTo(MissionStatus.CANCELLED);
        verify(missionPaymentEligibilityService, never()).isResourceAssignmentReady(any());
    }

    @Test
    void acceptingLastCrewKeepsMissionAwaitingPreflightUntilHandover() {
        Mission mission = buildMission("resource-ready", MissionStatus.PENDING_CONFIRMATION);
        var crew = java.util.Arrays.stream(MissionStaffRole.values())
                .map(role -> staffAssignment(mission, role.name(), role,
                        role == MissionStaffRole.PILOT ? "PENDING" : "ACCEPTED"))
                .toList();
        MissionDeviceAssignment device = new MissionDeviceAssignment();
        device.setMission(mission);
        device.setDevice(new com.ondemandmonitoring.device.domain.Device());
        device.setDeviceRole(com.ondemandmonitoring.mission.enums.DeviceRole.MAIN);
        device.setIsCurrent(true);
        device.setCheckupStatus(com.ondemandmonitoring.mission.enums.MissionDeviceCheckStatus.PENDING);
        when(missionRepository.findById("resource-ready")).thenReturn(Optional.of(mission));
        when(missionStaffAssignmentRepository.findAllByMissionIdAndStaffIdAndIsCurrentTrueOrderByAssignedAtDesc(
                "resource-ready", MissionStaffRole.PILOT.name())).thenReturn(List.of(crew.getFirst()));
        when(missionStaffAssignmentRepository.findByMissionId("resource-ready")).thenReturn(crew);
        when(missionDeviceAssignmentRepository.findByMissionId("resource-ready")).thenReturn(List.of(device));
        when(missionRepository.save(mission)).thenReturn(mission);

        MissionResponse result = missionService.acceptMission(
                "resource-ready", MissionStaffRole.PILOT.name());

        assertThat(result.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
    }

    @Test
    void startWorkflowMovesHandedOverMissionToInProgress() {
        Mission mission = buildMission("workflow-ready", MissionStatus.READY);
        readyToStart(mission);
        when(missionRepository.findById(mission.getId())).thenReturn(Optional.of(mission));
        when(missionRepository.save(mission)).thenReturn(mission);
        assertThat(missionService.startMission(mission.getId()).getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
        assertThat(mission.getActualStartAt()).isNotNull();
    }

    @Test
    void staffListExcludesPlanningMissionsAndUnfinalizedPlans() {
        Mission draft = buildMission("draft-hidden", MissionStatus.PLANNING);
        Mission unpublished = buildMission("plan-hidden", MissionStatus.PENDING_CONFIRMATION);
        unpublished.getOrder().getExecutionPlan().setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.DRAFT);
        Mission published = buildMission("published", MissionStatus.PENDING_CONFIRMATION);
        when(missionRepository.findByStaffIdAndStatusIn(eq("staff-1"), anyList()))
                .thenReturn(List.of(draft, unpublished, published));
        assertThat(missionService.getByStaffId("staff-1")).hasSize(1);
        verify(missionMapper, never()).toResponse(draft);
        verify(missionMapper, never()).toResponse(unpublished);
        verify(missionMapper).toResponse(published);
    }

    @Test
    void searchStaffMissionsMapsRepositoryPage() {
        Mission mission = new Mission();
        mission.setMissionCode("MS-001");
        mission.setStatus(MissionStatus.PENDING_CONFIRMATION);
        PageRequest pageable = PageRequest.of(0, 20);
        when(missionRepository.findAll(any(Specification.class), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(mission), pageable, 1));

        var result = missionService.searchStaffMissions(MissionStatus.PENDING_CONFIRMATION,
                Instant.parse("2026-09-20T17:00:00Z"),
                Instant.parse("2026-09-27T17:00:00Z"), pageable);

        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getMissionCode()).isEqualTo("MS-001");
        assertThat(result.getTotalItems()).isEqualTo(1);
    }

    // =========================================================================
    // F3.1 – Staff Acceptance / Rejection
    // =========================================================================
    @Nested
    @DisplayName("F3.1 - Staff Acceptance & Rejection")
    class F3_1_OperatorAcceptanceAndRejection {

        @Test
        void assignStaff_rejectsMissionOutsidePlanning() {
            Mission mission = buildMission("m-assign", MissionStatus.READY);
            when(missionRepository.findById("m-assign")).thenReturn(Optional.of(mission));
            when(orderRepository.findById("unit-order"))
                    .thenReturn(Optional.of(new com.ondemandmonitoring.order.domain.Order()));

            AssignStaffRequest request = AssignStaffRequest.builder().staffId("op-01").build();
            assertThatThrownBy(() -> missionService.assignStaff("m-assign", request))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("PLANNING");
        }

        @Test
        void assigningAdditionalRolesToOneStaffKeepsOneScheduleEntry() {
            Mission mission = buildMission("m-multi-role", MissionStatus.PLANNING);
            mission.setScheduledStartAt(Instant.now().plusSeconds(3600));
            mission.setScheduledEndAt(Instant.now().plusSeconds(7200));
            User staff = new User();
            staff.setId("staff-1");
            var existingRole = staffAssignment(mission, "staff-1", MissionStaffRole.PILOT, "PLANNING");
            existingRole.setStaff(staff);
            existingRole.setIsCurrent(false);
            UserSchedule existingSchedule = UserSchedule.builder()
                    .staff(staff)
                    .startTime(mission.getScheduledStartAt())
                    .endTime(mission.getScheduledEndAt())
                    .scheduleType(UserScheduleType.MISSION)
                    .referenceId(mission.getId())
                    .status(UserScheduleStatus.SCHEDULED)
                    .build();

            when(missionRepository.findById("m-multi-role")).thenReturn(Optional.of(mission));
            when(missionRepository.findOrderIdByMissionId("m-multi-role"))
                    .thenReturn(Optional.of("order-m-multi-role"));
            when(orderRepository.findById("order-m-multi-role"))
                    .thenReturn(Optional.of(new com.ondemandmonitoring.order.domain.Order()));
            when(staffDirectory.requireActiveStaff("staff-1")).thenReturn(staff);
            when(missionStaffAssignmentRepository.findByMissionId("m-multi-role"))
                    .thenReturn(List.of(existingRole));
            when(userScheduleRepository.findByReferenceId("m-multi-role"))
                    .thenReturn(List.of(existingSchedule));
            when(userScheduleRepository.findByStaffId("staff-1"))
                    .thenReturn(List.of(existingSchedule));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            AssignStaffRequest request = AssignStaffRequest.builder()
                    .staffId("staff-1")
                    .assignedRoles(List.of("OPERATOR", "MAINTAINER", "INSPECTOR"))
                    .build();
            missionService.assignStaff("m-multi-role", request);

            verify(missionStaffAssignmentRepository).saveAll(argThat(assignments -> {
                var saved = new java.util.ArrayList<MissionStaffAssignment>();
                assignments.forEach(saved::add);
                return saved.size() == 3
                        && saved.stream().allMatch(assignment ->
                                assignment.getStaff().getId().equals("staff-1"))
                        && saved.stream().map(MissionStaffAssignment::getAssignedRole).collect(
                                java.util.stream.Collectors.toSet()).equals(java.util.EnumSet.of(
                                        MissionStaffRole.OPERATOR,
                                        MissionStaffRole.MAINTAINER,
                                        MissionStaffRole.INSPECTOR));
            }));
            verify(userScheduleRepository, never()).save(any(UserSchedule.class));
        }

        @Test
        void removingOneRoleDoesNotCancelScheduleWhileStaffKeepsAnotherRole() {
            Mission mission = buildMission("m-multi-role-ready", MissionStatus.PLANNING);
            User staff = new User();
            staff.setId("staff-1");
            MissionStaffAssignment pilot = staffAssignment(
                    mission, "staff-1", MissionStaffRole.PILOT, "PENDING");
            pilot.setId("pilot-assignment");
            pilot.setStaff(staff);
            MissionStaffAssignment operator = staffAssignment(
                    mission, "staff-1", MissionStaffRole.OPERATOR, "PENDING");
            operator.setStaff(staff);
            UserSchedule schedule = UserSchedule.builder()
                    .staff(staff)
                    .startTime(Instant.now().plusSeconds(3600))
                    .endTime(Instant.now().plusSeconds(7200))
                    .scheduleType(UserScheduleType.MISSION)
                    .referenceId(mission.getId())
                    .status(UserScheduleStatus.SCHEDULED)
                    .build();

            when(missionRepository.findById("m-multi-role-ready")).thenReturn(Optional.of(mission));
            when(missionRepository.findOrderIdByMissionId("m-multi-role-ready"))
                    .thenReturn(Optional.of("order-m-multi-role-ready"));
            when(orderRepository.findById("order-m-multi-role-ready"))
                    .thenReturn(Optional.of(new com.ondemandmonitoring.order.domain.Order()));
            when(missionStaffAssignmentRepository.findById("pilot-assignment"))
                    .thenReturn(Optional.of(pilot));
            when(missionStaffAssignmentRepository.findByMissionId("m-multi-role-ready"))
                    .thenReturn(List.of(pilot, operator));
            when(missionDeviceAssignmentRepository.findByMissionId("m-multi-role-ready"))
                    .thenReturn(List.of());
            when(userScheduleRepository.findByReferenceId("m-multi-role-ready"))
                    .thenReturn(List.of(schedule));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            missionService.removeStaff("m-multi-role-ready", "pilot-assignment");

            verify(missionStaffAssignmentRepository).saveAndFlush(pilot);
            verify(missionStaffAssignmentRepository, never()).delete(pilot);
            assertThat(pilot.getReleasedAt()).isNotNull();
            assertThat(pilot.getIsCurrent()).isFalse();
            assertThat(pilot.getReleaseReason()).isEqualTo("REMOVED_BY_MANAGER");
            assertThat(operator.getIsCurrent()).isTrue();
            assertThat(schedule.getStatus()).isEqualTo(UserScheduleStatus.SCHEDULED);
        }

        @Test
        @DisplayName("1. acceptMission succeeds while awaiting confirmation")
        void acceptMission_success() {
            Mission mission = buildMission("m-1", MissionStatus.PENDING_CONFIRMATION);
            when(missionRepository.findById("m-1")).thenReturn(Optional.of(mission));
            MissionStaffAssignment assignment = staffAssignment(mission, "op-01", "PENDING");
            when(missionStaffAssignmentRepository.findAllByMissionIdAndStaffIdAndIsCurrentTrueOrderByAssignedAtDesc("m-1", "op-01"))
                    .thenReturn(List.of(assignment));
            when(missionStaffAssignmentRepository.findAllByMissionIdAndIsCurrentTrue("m-1"))
                    .thenReturn(List.of(assignment,
                            staffAssignment(mission, "payload", MissionStaffRole.OPERATOR, "ACCEPTED"),
                            staffAssignment(mission, "maintainer", MissionStaffRole.MAINTAINER, "ACCEPTED"),
                            staffAssignment(mission, "inspector", MissionStaffRole.INSPECTOR, "ACCEPTED")));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            MissionResponse result = missionService.acceptMission("m-1", "op-01");

            assertThat(result.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
            assertThat(assignment.getResponseStatus()).isEqualTo(MissionStaffAssignmentStatus.ACCEPTED);
            assertThat(assignment.getRespondedAt()).isNotNull();
            verify(missionStaffAssignmentRepository).saveAll(List.of(assignment));
        }

        @Test
        void oneStaffCanAcceptAllAssignedRolesAndWaitForInspectorStart() {
            Mission mission = buildMission("m-solo", MissionStatus.PENDING_CONFIRMATION);
            var assignments = java.util.Arrays.stream(MissionStaffRole.values())
                    .map(role -> staffAssignment(mission, "seed-staff-1", role, "PENDING"))
                    .toList();
            when(missionRepository.findById("m-solo")).thenReturn(Optional.of(mission));
            when(missionStaffAssignmentRepository.findAllByMissionIdAndStaffIdAndIsCurrentTrueOrderByAssignedAtDesc(
                    "m-solo", "seed-staff-1"))
                    .thenReturn(assignments);
            when(missionStaffAssignmentRepository.findAllByMissionIdAndIsCurrentTrue("m-solo"))
                    .thenReturn(assignments);
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            MissionResponse result = missionService.acceptMission("m-solo", "seed-staff-1");

            assertThat(result.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
            assertThat(assignments).allMatch(entry -> entry.getResponseStatus() == MissionStaffAssignmentStatus.ACCEPTED);
            verify(missionStaffAssignmentRepository).saveAll(assignments);
        }

        @Test
        @DisplayName("2. acceptMission throws exception when mission not found")
        void acceptMission_notFound_throws() {
            when(missionRepository.findById("m-missing")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> missionService.acceptMission("m-missing", "op-01"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("Mission not found");
        }

        @Test
        @DisplayName("3. acceptMission throws exception when status is invalid")
        void acceptMission_wrongStatus_throws() {
            Mission mission = buildMission("m-1", MissionStatus.IN_PROGRESS);
            when(missionRepository.findById("m-1")).thenReturn(Optional.of(mission));
            assertThatThrownBy(() -> missionService.acceptMission("m-1", "op-01"))
                    .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                    .isEqualTo(ErrorCode.MISSION_STATUS_INVALID);
            verify(missionStaffAssignmentRepository, never()).saveAll(any());
        }

        @Test
        @DisplayName("4. acceptMission rejects wrong staff before planning")
        void acceptMission_wrongOperator_doesNotPlan() {
            Mission mission = buildMission("m-operator", MissionStatus.PENDING_CONFIRMATION);
            when(missionRepository.findById("m-operator")).thenReturn(Optional.of(mission));

            assertThatThrownBy(() -> missionService.acceptMission("m-operator", "op-other"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("Staff is not assigned to mission");
        }

        @Test
        @DisplayName("8. rejectMission succeeds while awaiting confirmation")
        void rejectMission_success() {
            Mission mission = buildMission("m-2", MissionStatus.PENDING_CONFIRMATION);
            MissionStaffAssignment assignment = staffAssignment(mission, "op-01", "PENDING");
            when(missionStaffAssignmentRepository.findAllByMissionIdAndStaffIdAndIsCurrentTrueOrderByAssignedAtDesc("m-2", "op-01"))
                    .thenReturn(List.of(assignment));
            when(missionRepository.findById("m-2")).thenReturn(Optional.of(mission));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            MissionResponse result = missionService.rejectMission("m-2", "op-01", "Trùng lịch cá nhân");

            assertThat(result.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
            assertThat(assignment.getResponseStatus()).isEqualTo(MissionStaffAssignmentStatus.REJECTED);
            assertThat(assignment.getDeclineReason()).isNotBlank();
            assertThat(assignment.getRespondedAt()).isNotNull();
            verify(missionStaffAssignmentRepository).saveAll(List.of(assignment));
        }

        @Test
        @DisplayName("9. rejectMission throws exception when mission not found")
        void rejectMission_notFound_throws() {
            when(missionRepository.findById("m-missing")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> missionService.rejectMission("m-missing", "op-01", "Bận"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("Mission not found");
        }

        @Test
        @DisplayName("10. rejectMission throws exception when status is invalid")
        void rejectMission_wrongStatus_throws() {
            Mission mission = buildMission("m-2", MissionStatus.IN_PROGRESS);
            when(missionRepository.findById("m-2")).thenReturn(Optional.of(mission));

            assertThatThrownBy(() -> missionService.rejectMission("m-2", "op-01", "Trùng lịch"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("awaiting staff confirmation");
        }
    }

    // =========================================================================
    // Control Handover
    // =========================================================================
    @Nested
    @DisplayName("Control Handover")
    class ControlHandoverTests {

        @Test
        @DisplayName("5. handoverControl moves confirmed crew with passed preflight to READY")
        void handoverControl_success() {
            Mission mission = buildMission("m-5", MissionStatus.PENDING_CONFIRMATION);
            var crew = readyForHandover(mission);
            when(missionRepository.findById(mission.getId())).thenReturn(Optional.of(mission));
            when(missionRepository.save(mission)).thenReturn(mission);
            var operator = crew.stream().filter(a -> a.getAssignedRole() == MissionStaffRole.OPERATOR).findFirst().orElseThrow();
            assertThat(missionService.handoverControl(mission.getId(), operator.getStaff().getId()).getStatus())
                    .isEqualTo(MissionStatus.READY);
            verify(controlHandoverRepository).save(argThat(h -> h.getStaffAssignment() == operator
                    && h.getMissionDeviceAssignment().getDeviceRole() == com.ondemandmonitoring.mission.enums.DeviceRole.MAIN
                    && "CONFIRMED".equals(h.getStatus()) && h.getConfirmedAt() != null));
        }

        @Test
        @DisplayName("6. handoverControl rejects a mission outside confirmation")
        void handoverControl_invalidStatus_throws() {
            Mission mission = buildMission("m-5", MissionStatus.IN_PROGRESS);
            when(missionRepository.findById("m-5")).thenReturn(Optional.of(mission));
            assertThatThrownBy(() -> missionService.handoverControl("m-5", "op-new"))
                    .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                    .isEqualTo(ErrorCode.MISSION_STATUS_INVALID);
            verify(controlHandoverRepository, never()).save(any());
        }
    }

    // =========================================================================
    // F3.3 – Takeoff & Execution Lifecycle
    // =========================================================================
    @Nested
    @DisplayName("F3.3 - Takeoff & Flight Lifecycle")
    class F3_3_TakeoffAndFlightLifecycle {

        @Test
        @DisplayName("startMission is blocked until the flight permit is approved")
        void startMission_withoutApprovedPermit_throws() {
            Mission mission = buildMission("m-no-permit", MissionStatus.READY);
            mission.getOrder().getExecutionPlan().setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED);
            mission.getOrder().getExecutionPlan().setRevision(1L);
            FlightPermit.pendingFor(mission).setStatus(FlightPermitStatus.PENDING);
            doThrow(new ApiException(ErrorCode.INVALID_REQUEST, "Flight permit must be approved before the mission can start"))
                    .when(flightPermitService).requireApprovedForExecution(mission);
            when(missionRepository.findById("m-no-permit")).thenReturn(Optional.of(mission));

            assertThatThrownBy(() -> missionService.startMission("m-no-permit"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("Flight permit must be approved");
        }

        @Test
        @DisplayName("startMission succeeds after permit and preflight are ready")
        void startMission_successAfterPreflight() {
            Mission mission = buildMission("m-7", MissionStatus.READY);
            var assignment = readyToStart(mission);
            when(missionRepository.findById(mission.getId())).thenReturn(Optional.of(mission));
            when(missionRepository.save(mission)).thenReturn(mission);
            MissionResponse result = missionService.startMission(mission.getId());
            assertThat(result.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
            assertThat(mission.getActualStartAt()).isNotNull();
            assertThat(assignment.getStatus()).isEqualTo(MissionDeviceAssignmentStatus.IN_PROGRESS);
            assertThat(assignment.getDevice().getStatus()).isEqualTo(DeviceStatus.ACTIVE_MISSION);
            verify(flightPermitService).requireApprovedForExecution(mission);
        }
    }

    // =========================================================================
    // F3.4 & F3.5 - Postflight, Completion & Failure
    // =========================================================================
    @Nested
    @DisplayName("F3.4 & F3.5 - Postflight, Completion & Failure")
    class F3_4_And_F3_5_PostflightCompletionAndFailure {

        @Test
        @DisplayName("1. startPostflightChecking success when RETURNING")
        void startPostflightChecking_success() {
            Mission mission = buildMission("m-pf", MissionStatus.IN_PROGRESS);
            var device = currentDevice(mission, buildDevice("DEV", DeviceStatus.RETURNING), MissionDeviceAssignmentStatus.RETURNING);
            when(missionRepository.findById(mission.getId())).thenReturn(Optional.of(mission));
            when(missionRepository.save(mission)).thenReturn(mission);
            assertThat(missionService.startPostDeviceChecking(mission.getId()).getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
            assertThat(device.getStatus()).isEqualTo(MissionDeviceAssignmentStatus.POSTFLIGHT_CHECKING);
            verify(postDeviceCheckRepository, never()).save(any());
        }

        @Test
        @DisplayName("2. startPostflightChecking throws exception when status is not RETURNING")
        void startPostflightChecking_invalidStatus_throws() {
            Mission mission = buildMission("m-pf", MissionStatus.IN_PROGRESS);
            mission.setActualStartAt(Instant.now());
            var device = currentDevice(mission, buildDevice("DEV", DeviceStatus.ACTIVE_MISSION), MissionDeviceAssignmentStatus.IN_PROGRESS);
            when(missionRepository.findById(mission.getId())).thenReturn(Optional.of(mission));
            assertThatThrownBy(() -> missionService.startPostDeviceChecking(mission.getId()))
                    .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                    .isEqualTo(ErrorCode.MISSION_STATUS_INVALID);
            assertThat(device.getStatus()).isEqualTo(MissionDeviceAssignmentStatus.IN_PROGRESS);
        }

        @Test
        @DisplayName("3. completeMission success after postcheck is ready for review")
        void completeMission_success() {
            Mission mission = buildMission("m-8", MissionStatus.IN_PROGRESS);
            mission.setActualEndAt(Instant.now());
            Device device = buildDevice("DEV-01", DeviceStatus.AVAILABLE);
            MissionDeviceAssignment mda = new MissionDeviceAssignment();
            mda.setDevice(device);
            when(missionDeviceAssignmentRepository.findFirstByMissionIdOrderByCreatedAtDesc("m-8"))
                    .thenReturn(Optional.of(mda));

            when(missionRepository.findById("m-8")).thenReturn(Optional.of(mission));
            when(missionRepository.findByIdForUpdate("m-8")).thenReturn(Optional.of(mission));
            currentDevice(mission, device, MissionDeviceAssignmentStatus.COMPLETED);
            when(postDeviceCheckRepository.findFirstByMissionIdOrderByCreatedAtDesc("m-8"))
                    .thenReturn(Optional.of(new PersistedPostDeviceCheck()));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            MissionResponse result = missionService.completeMission("m-8");

            assertThat(result.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
            assertThat(mission.getCompletedAt()).isNotNull();
            assertThat(device.getStatus()).isEqualTo(DeviceStatus.AVAILABLE);
        }

        @Test
        void incompleteBusinessChecklistBlocksAcceptanceWithoutReleasingReportingAssignments() {
            Mission mission = buildMission("m-business", MissionStatus.IN_PROGRESS);
            mission.setActualEndAt(Instant.now());
            var order = new com.ondemandmonitoring.order.domain.Order(); order.setId("o"); mission.setOrder(order);
            order.getExecutionPlan().setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED);
            order.getExecutionPlan().setRevision(1);
            when(orderRepository.findByIdForUpdate("o")).thenReturn(Optional.of(order));
            when(orderRepository.findById("o")).thenReturn(Optional.of(order));
            Device device = buildDevice("DEV-01", DeviceStatus.RETURNING);
            var deviceAssignment = new MissionDeviceAssignment(); deviceAssignment.setDevice(device);
            var staffAssignment = new MissionStaffAssignment();
            deviceAssignment.setIsCurrent(true);
            staffAssignment.setIsCurrent(true);
            when(missionRepository.findById(mission.getId())).thenReturn(Optional.of(mission));
            when(missionRepository.findByIdForUpdate(mission.getId())).thenReturn(Optional.of(mission));
            when(missionRepository.save(any())).thenAnswer(call -> call.getArgument(0));
            when(missionDeviceAssignmentRepository.findFirstByMissionIdOrderByCreatedAtDesc(mission.getId()))
                    .thenReturn(Optional.of(deviceAssignment));
            when(missionDeviceAssignmentRepository.findByMissionId(mission.getId())).thenReturn(List.of(deviceAssignment));
            when(missionStaffAssignmentRepository.findByMissionId(mission.getId())).thenReturn(List.of(staffAssignment));
            when(postDeviceCheckRepository.findFirstByMissionIdOrderByCreatedAtDesc(mission.getId()))
                    .thenReturn(Optional.of(new PersistedPostDeviceCheck()));
            var resultRepository = mock(com.ondemandmonitoring.mission.repository.MissionResultRepository.class);
            var itemRepository = mock(com.ondemandmonitoring.order.repository.OrderChecklistItemRepository.class);
            var executionRepository = mock(com.ondemandmonitoring.mission.repository.MissionChecklistExecutionRepository.class);
            var auth = mock(IMissionAuthorizationService.class);
            when(auth.canExecuteMonitoringChecklist(mission.getId())).thenReturn(true);
            var item = new com.ondemandmonitoring.order.domain.OrderChecklistItem(); item.setId("pending-item"); item.setOrder(order);
            when(itemRepository.findAllByOrderIdInOrderByDisplayOrderAscIdAsc(List.of("o"))).thenReturn(List.of(item));
            var checklist = new com.ondemandmonitoring.mission.service.impl.MissionChecklistExecutionServiceImpl(
                    missionRepository, ScopeTestFixture.validScope(), executionRepository, resultRepository, auth, authenticatedUserResolver,
                    org.mapstruct.factory.Mappers.getMapper(com.ondemandmonitoring.mission.mapper.MissionChecklistExecutionMapper.class), com.ondemandmonitoring.mission.service.EvidenceTestFixture.emptyService(),
                    mock(com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService.class));
            ReflectionTestUtils.setField(checklist, "inspectionCorrections", mock(com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionPolicy.class));
            assertThat(checklist.isReadyForSubmission(mission)).isFalse();
            var results = new com.ondemandmonitoring.mission.service.impl.MissionResultService(
                    resultRepository, missionRepository, mock(com.ondemandmonitoring.media.repository.MediaAssetRepository.class),
                    mock(com.ondemandmonitoring.media.service.IMediaAssetService.class),
                    mock(com.ondemandmonitoring.mission.mapper.MissionResultMapper.class),
                    new com.ondemandmonitoring.order.service.impl.OrderExecutionCompletionPolicy(orderRepository, missionRepository, resultRepository, checklist,
                            mock(com.ondemandmonitoring.order.repository.OrderChecklistItemRepository.class),
                            mock(com.ondemandmonitoring.mission.repository.MissionChecklistAssignmentRepository.class),
                            new com.ondemandmonitoring.mission.service.impl.ExecutionPlanCoverageService()),
                    checklist, authenticatedUserResolver, auth);
            org.springframework.test.util.ReflectionTestUtils.setField(missionService, "missionResultService", results);
            org.springframework.test.util.ReflectionTestUtils.setField(missionService, "checklistExecutionService", checklist);

            assertThatThrownBy(() -> missionService.completeMission(mission.getId()))
                    .isInstanceOf(ApiException.class)
                    .extracting(exception -> ((ApiException) exception).getErrorCode())
                    .isEqualTo(ErrorCode.CHECKLIST_NOT_READY);
            assertThat(deviceAssignment.getReleasedAt()).isNull();
            assertThat(staffAssignment.getReleasedAt()).isNull();
            verify(resultRepository, never()).save(any());
            assertThat(mission.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
        }

        @Test
        @DisplayName("4. completeMission rejects a mission awaiting crew confirmation")
        void completeMission_invalidStatus_throws() {
            Mission mission = buildMission("m-8", MissionStatus.PENDING_CONFIRMATION);
            when(missionRepository.findById("m-8")).thenReturn(Optional.of(mission));
            when(missionRepository.findByIdForUpdate("m-8")).thenReturn(Optional.of(mission));

            assertThatThrownBy(() -> missionService.completeMission("m-8"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("recorded post-flight inspection");
        }

        @Test
        void completeMission_rejectsMissingPostflightInspection() {
            Mission mission = buildMission("m-8", MissionStatus.IN_PROGRESS);
            mission.setActualEndAt(Instant.now());
            when(missionRepository.findById("m-8")).thenReturn(Optional.of(mission));
            when(missionRepository.findByIdForUpdate("m-8")).thenReturn(Optional.of(mission));
            when(postDeviceCheckRepository.findFirstByMissionIdOrderByCreatedAtDesc("m-8"))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> missionService.completeMission("m-8"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("post-flight inspection");
        }

        @Test
        @DisplayName("5. failMission rejects an airborne mission")
        void failMission_airborneMissionMustCloseFlightOperationsFirst() {
            Mission mission = buildMission("m-9", MissionStatus.IN_PROGRESS);
            Device device = buildDevice("DEV-01", DeviceStatus.ACTIVE_MISSION);
            MissionDeviceAssignment mda = new MissionDeviceAssignment();
            mda.setDevice(device);
            when(missionDeviceAssignmentRepository.findFirstByMissionIdOrderByCreatedAtDesc("m-9"))
                    .thenReturn(Optional.of(mda));

            when(missionRepository.findById("m-9")).thenReturn(Optional.of(mission));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            assertThatThrownBy(() -> missionService.failMission("m-9", "GPS lost"))
                    .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                    .isEqualTo(com.ondemandmonitoring.common.exception.ErrorCode.MISSION_STATUS_INVALID);
            assertThat(mission.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
            assertThat(device.getStatus()).isEqualTo(DeviceStatus.ACTIVE_MISSION);
            verify(resourceTimeLockRepository,never()).saveAllAndFlush(anyIterable());
        }

        @Test
        @DisplayName("6. updatePostFlightStatus closes device operations and preserves Inspector acceptance")
        void updatePostFlightStatus_success() {
            Mission mission = buildMission("m-post", MissionStatus.IN_PROGRESS);
            Device device = buildDevice("DEV-01", DeviceStatus.RETURNING);
            var mda = currentDevice(mission, device, MissionDeviceAssignmentStatus.POSTFLIGHT_CHECKING);
            var crew = new MissionStaffAssignment(); crew.setIsCurrent(true); var staff = new User(); staff.setId("postflight-staff"); crew.setStaff(staff);
            when(missionStaffAssignmentRepository.findByMissionId("m-post")).thenReturn(List.of(crew));
            var schedule = new com.ondemandmonitoring.userschedule.domain.UserSchedule();
            schedule.setScheduleType(com.ondemandmonitoring.userschedule.enums.UserScheduleType.MISSION);
            schedule.setStatus(com.ondemandmonitoring.userschedule.enums.UserScheduleStatus.SCHEDULED);
            when(userScheduleRepository.findByReferenceId("m-post")).thenReturn(List.of(schedule));
            var deviceLock = new com.ondemandmonitoring.mission.domain.ResourceTimeLock(); deviceLock.setResourceId(device.getId());
            var staffLock = new com.ondemandmonitoring.mission.domain.ResourceTimeLock(); staffLock.setResourceId(staff.getId());
            when(resourceTimeLockRepository.findByMissionId("m-post")).thenReturn(List.of(deviceLock,staffLock));

            when(missionRepository.findById("m-post")).thenReturn(Optional.of(mission));
            when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            MissionResponse result = missionService.updatePostFlightStatus("m-post", DeviceStatus.AVAILABLE,
                    "Cánh quạt bình thường");

            assertThat(device.getStatus()).isEqualTo(DeviceStatus.AVAILABLE);
            assertThat(result.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
            assertThat(deviceLock.getReleasedAt()).isNotNull(); assertThat(staffLock.getReleasedAt()).isNotNull();
            assertThat(deviceLock.getReleaseReason()).isEqualTo("POSTFLIGHT_COMPLETE");
            verify(resourceTimeLockRepository,never()).deleteAll(anyIterable());
            assertThat(schedule.getStatus()).isEqualTo(com.ondemandmonitoring.userschedule.enums.UserScheduleStatus.COMPLETED);
            assertThat(mission.getActualEndAt()).isNotNull();
            assertThat(mda.getReleasedAt()).isNull(); assertThat(crew.getReleasedAt()).isNull();
        }

        @Test
        @DisplayName("7. updatePostFlightStatus throws exception if mission has no assigned device")
        void updatePostFlightStatus_noDeviceAssigned_throws() {
            Mission mission = buildMission("m-nodev", MissionStatus.IN_PROGRESS);
            when(missionDeviceAssignmentRepository.findFirstByMissionIdOrderByCreatedAtDesc("m-nodev"))
                    .thenReturn(Optional.empty());

            when(missionRepository.findById("m-nodev")).thenReturn(Optional.of(mission));

            assertThatThrownBy(() -> missionService.updatePostFlightStatus("m-nodev", DeviceStatus.AVAILABLE, "Notes"))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("no current main device assignment");
        }
    }

    // =========================================================================
    // Acceptance Criteria Tests
    // =========================================================================
    @Nested
    @DisplayName("AC – Resource Assignment & Safety")
    class AC_ResourceAssignmentAndSafety {

        @Test
        @DisplayName("AC-1. assignDevice throws when device is under MAINTENANCE")
        void assignDevice_maintenanceDevice_blocked() {
            Mission mission = buildMission("m-assign", MissionStatus.PLANNING);
            mission.setScheduledStartAt(Instant.now().plusSeconds(3600));
            mission.setScheduledEndAt(Instant.now().plusSeconds(7200));
            Device maintenanceDevice = buildDevice("DEV-BROKEN", DeviceStatus.MAINTENANCE);

            when(missionRepository.findById("m-assign")).thenReturn(Optional.of(mission));
            when(orderRepository.findById("unit-order"))
                    .thenReturn(Optional.of(new com.ondemandmonitoring.order.domain.Order()));
            when(deviceRepository.findById("DEV-BROKEN-id")).thenReturn(Optional.of(maintenanceDevice));

            AssignDeviceRequest request = new AssignDeviceRequest();
            request.setDeviceId("DEV-BROKEN-id");

            assertThatThrownBy(() -> missionService.assignDevice("m-assign", request))
                    .isInstanceOf(ApiException.class)
                    .hasMessageContaining("MAINTENANCE");
        }

    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private Mission buildMission(String id, MissionStatus status) {
        Mission m = new Mission();
        m.setId(id);
        m.setMissionCode("MC-" + id);
        m.setStatus(status);
        FlightPermit.pendingFor(m).setStatus(FlightPermitStatus.APPROVED);
        var order = new com.ondemandmonitoring.order.domain.Order(); order.setId("order-" + id);
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.APPROVED);
        order.getExecutionPlan().setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED);
        order.getExecutionPlan().setRevision(1);
        m.setOrder(order);
        lenient().when(missionRepository.findOrderIdByMissionId(id)).thenReturn(Optional.of(order.getId()));
        lenient().when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        lenient().when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        var quote = new com.ondemandmonitoring.finance.domain.Quote();
        quote.setStatus(com.ondemandmonitoring.finance.enums.QuoteStatus.ACCEPTED_BY_CUSTOMER);
        var invoice = new com.ondemandmonitoring.finance.domain.Invoice();
        invoice.setOrder(order); invoice.setQuote(quote);
        invoice.setStatus(com.ondemandmonitoring.finance.enums.InvoiceStatus.PAID);
        invoice.setPaidAmount(new java.math.BigDecimal("100"));
        invoice.setTotalAmount(new java.math.BigDecimal("100")); invoice.setRemainingAmount(java.math.BigDecimal.ZERO);
        lenient().when(invoiceRepository.findByOrderId(order.getId())).thenReturn(Optional.of(invoice));
        return m;
    }

    @Test
    void technicalIsNotRequiredForControlHandover() {
        var mission = buildMission("crew", MissionStatus.PENDING_CONFIRMATION);
        readyForHandover(mission);
        when(missionRepository.findById("crew")).thenReturn(Optional.of(mission));
        when(missionRepository.save(mission)).thenReturn(mission);
        assertThat(missionService.handoverControl("crew", MissionStaffRole.OPERATOR.name()).getStatus())
                .isEqualTo(MissionStatus.READY);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = MissionStaffRole.class,
            names = {"PILOT", "OPERATOR", "MAINTAINER", "INSPECTOR"})
    void missingAnyOperationalRolePreventsHandover(MissionStaffRole missing) {
        var mission = buildMission("crew", MissionStatus.PENDING_CONFIRMATION);
        var crew = readyForHandover(mission).stream().filter(actor -> actor.getAssignedRole() != missing).toList();
        when(missionStaffAssignmentRepository.findByMissionId("crew")).thenReturn(crew);
        when(missionRepository.findById("crew")).thenReturn(Optional.of(mission));
        assertThatThrownBy(() -> missionService.handoverControl("crew", MissionStaffRole.OPERATOR.name()))
                .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                .isEqualTo(ErrorCode.MISSION_STATUS_INVALID);
        assertThat(mission.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
        verify(controlHandoverRepository, never()).save(any());
    }

    @Test
    void allFourRolesMustAcceptBeforeHandover() {
        var mission = buildMission("crew", MissionStatus.PENDING_CONFIRMATION);
        var crew = readyForHandover(mission);
        when(missionRepository.findById("crew")).thenReturn(Optional.of(mission));
        when(missionRepository.save(mission)).thenReturn(mission);
        assertThat(missionService.handoverControl("crew", MissionStaffRole.OPERATOR.name()).getStatus())
                .isEqualTo(MissionStatus.READY);
        mission.setStatus(MissionStatus.PENDING_CONFIRMATION);
        crew.getFirst().setResponseStatus(MissionStaffAssignmentStatus.PENDING);
        assertThatThrownBy(() -> missionService.handoverControl("crew", MissionStaffRole.OPERATOR.name()))
                .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                .isEqualTo(ErrorCode.MISSION_STATUS_INVALID);
        verify(controlHandoverRepository, times(1)).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"released", "inactive", "historical"})
    void unusableAcceptedCrewMustNotScheduleMission(String state) {
        var mission = buildMission("crew-invalid", MissionStatus.PENDING_CONFIRMATION);
        var crew = java.util.Arrays.stream(MissionStaffRole.values())
                .map(role -> staffAssignment(mission, role.name(), role, "ACCEPTED")).toList();
        var operator = crew.stream().filter(entry -> entry.getAssignedRole() == MissionStaffRole.OPERATOR)
                .findFirst().orElseThrow();
        switch (state) {
            case "released" -> operator.setReleasedAt(Instant.now());
            case "inactive" -> operator.getStaff().setIsActive(false);
            case "historical" -> operator.setIsCurrent(false);
            default -> throw new AssertionError(state);
        }
        var pilot = crew.stream().filter(entry -> entry.getAssignedRole() == MissionStaffRole.PILOT)
                .findFirst().orElseThrow();
        pilot.setResponseStatus(MissionStaffAssignmentStatus.PENDING);
        when(missionRepository.findById("crew-invalid")).thenReturn(Optional.of(mission));
        when(missionStaffAssignmentRepository.findAllByMissionIdAndStaffIdAndIsCurrentTrueOrderByAssignedAtDesc(
                "crew-invalid", "PILOT")).thenReturn(List.of(pilot));
        when(missionStaffAssignmentRepository.findAllByMissionIdAndIsCurrentTrue("crew-invalid"))
                .thenReturn(crew);
        when(missionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(missionService.acceptMission("crew-invalid", "PILOT").getStatus())
                .isEqualTo(MissionStatus.PENDING_CONFIRMATION);
        assertThat((Boolean) org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                missionService, "hasRequiredCrewAssigned", "crew-invalid")).isFalse();
    }

    @Test
    void postflightAcceptanceReleaseAndNonCompliantBusinessReportRemainSeparate() {
        var mission = buildMission("integrated", MissionStatus.IN_PROGRESS);
        var order = new com.ondemandmonitoring.order.domain.Order(); order.setId("order");
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.APPROVED); mission.setOrder(order);
        when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(missionRepository.findOrderIdByMissionId(mission.getId())).thenReturn(Optional.of(order.getId()));
        when(missionRepository.findIdsByOrderIdOrderById(order.getId())).thenReturn(List.of(mission.getId()));
        order.getExecutionPlan().setStatus(com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED);
        order.getExecutionPlan().setRevision(1);
        var device = buildDevice("device", DeviceStatus.RETURNING);
        var deviceAssignment = currentDevice(mission, device, MissionDeviceAssignmentStatus.POSTFLIGHT_CHECKING);
        var crew = java.util.Arrays.stream(MissionStaffRole.values()).map(role -> {
            var entry = staffAssignment(mission, role.name(), role, "ACCEPTED");
            entry.getStaff().setIsActive(true);
            entry.getStaff().setRole(Role.builder().code(RoleCode.STAFF).active(true).build()); return entry;
        }).toList();
        var replaced = staffAssignment(mission, "old-inspector", MissionStaffRole.INSPECTOR, "ACCEPTED");
        replaced.setIsCurrent(false); replaced.setReleasedAt(Instant.now()); replaced.setReleaseReason("REPLACED");
        var history = new java.util.ArrayList<>(crew); history.add(replaced);
        when(missionRepository.findById("integrated")).thenReturn(Optional.of(mission));
        when(missionRepository.findByIdForUpdate("integrated")).thenReturn(Optional.of(mission));
        when(missionRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(missionDeviceAssignmentRepository.findFirstByMissionIdOrderByCreatedAtDesc("integrated"))
                .thenReturn(Optional.of(deviceAssignment));
        when(missionDeviceAssignmentRepository.findByMissionId("integrated")).thenReturn(List.of(deviceAssignment));
        when(missionStaffAssignmentRepository.findByMissionId("integrated")).thenReturn(history);
        when(postDeviceCheckRepository.findFirstByMissionIdOrderByCreatedAtDesc("integrated"))
                .thenReturn(Optional.of(new PersistedPostDeviceCheck()));
        var policy = new com.ondemandmonitoring.mission.service.impl.MissionAuthorizationServiceImpl(
                missionStaffAssignmentRepository, missionRepository, authenticatedUserResolver, mock(com.ondemandmonitoring.mission.repository.MissionResultRepository.class), ScopeTestFixture.validScope(), mock(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class));
        var handoff = new com.ondemandmonitoring.mission.service.impl.EvidenceHandoffPolicy(
                mock(com.ondemandmonitoring.mission.repository.MissionEvidenceSubmissionRepository.class),
                mock(com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository.class));
        ReflectionTestUtils.setField(policy, "evidenceHandoff", handoff);
        var correctionPolicy = mock(com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionPolicy.class);
        var items = mock(com.ondemandmonitoring.order.repository.OrderChecklistItemRepository.class);
        var executions = mock(com.ondemandmonitoring.mission.repository.MissionChecklistExecutionRepository.class);
        var resultRepo = mock(com.ondemandmonitoring.mission.repository.MissionResultRepository.class);
        var item = new com.ondemandmonitoring.order.domain.OrderChecklistItem(); item.setId("item"); item.setOrder(order);
        item.setEvidencePolicyVersion(0); item.setMinimumEvidenceCount(0);
        var execution = new com.ondemandmonitoring.mission.domain.MissionChecklistExecution();
        execution.setId("execution"); execution.setVersion(0L); execution.setMissionId(mission.getId());
        execution.setMission(mission); execution.setOrderId(order.getId()); execution.setOrderChecklistItemId(item.getId());
        execution.setOrderChecklistItem(item); execution.setExecutionStatus(com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus.PENDING);
        ScopeTestFixture.link(execution, mission);
        when(items.findAllByOrderIdInOrderByDisplayOrderAscIdAsc(List.of("order"))).thenReturn(List.of(item));
        when(executions.findOrderedByMissionId(mission.getId())).thenReturn(List.of(execution));
        when(executions.findById(execution.getId())).thenReturn(Optional.of(execution));
        when(executions.findByIdForUpdate(execution.getId())).thenReturn(Optional.of(execution));
        when(executions.updateIfVersionMatches(anyString(), anyLong(), anyString(), anyString(),
                nullable(String.class), nullable(String.class), nullable(Instant.class), nullable(Instant.class),
                nullable(String.class), any(Instant.class), nullable(String.class), nullable(String.class), nullable(Instant.class))).thenAnswer(call -> {
                    execution.setExecutionStatus(com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus.valueOf(call.getArgument(2)));
                    execution.setAssessmentStatus(com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus.valueOf(call.getArgument(3)));
                    execution.setObservation(call.getArgument(4));
                    execution.setUnableToVerifyReason(call.getArgument(5));
                    execution.setStartedAt(call.getArgument(6));
                    execution.setCompletedAt(call.getArgument(7));
                    execution.setLastModifiedBy(call.getArgument(8));
                    execution.setUpdatedAt(call.getArgument(9));
                    execution.setAssessmentNote(call.getArgument(10));
                    execution.setAssessedBy(call.getArgument(11));
                    execution.setAssessedAt(call.getArgument(12));
                    execution.setVersion(execution.getVersion() + 1);
                    return 1;
                });
        when(executions.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var checklist = new com.ondemandmonitoring.mission.service.impl.MissionChecklistExecutionServiceImpl(
                missionRepository, ScopeTestFixture.validScope(), executions, resultRepo, policy, authenticatedUserResolver,
                org.mapstruct.factory.Mappers.getMapper(com.ondemandmonitoring.mission.mapper.MissionChecklistExecutionMapper.class), com.ondemandmonitoring.mission.service.EvidenceTestFixture.emptyService(),
                mock(com.ondemandmonitoring.finance.service.IAcceptedChecklistGuidanceService.class));
        ReflectionTestUtils.setField(checklist, "inspectionCorrections", correctionPolicy);
        ReflectionTestUtils.setField(checklist, "inspectionMutation", mock(com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionMutationGuard.class));
        var planAssignments = mock(com.ondemandmonitoring.mission.repository.MissionChecklistAssignmentRepository.class);
        when(planAssignments.findActiveByOrderId(order.getId())).thenReturn(List.of(execution.getMissionChecklistAssignment()));
        var resultMapper = mock(com.ondemandmonitoring.mission.mapper.MissionResultMapper.class);
        var results = new com.ondemandmonitoring.mission.service.impl.MissionResultService(
                resultRepo, missionRepository, mock(com.ondemandmonitoring.media.repository.MediaAssetRepository.class),
                mock(com.ondemandmonitoring.media.service.IMediaAssetService.class), resultMapper,
                new com.ondemandmonitoring.order.service.impl.OrderExecutionCompletionPolicy(orderRepository, missionRepository, resultRepo, checklist,
                        items, planAssignments,
                        new com.ondemandmonitoring.mission.service.impl.ExecutionPlanCoverageService()),
                checklist, authenticatedUserResolver, policy);
        var delivery = mock(com.ondemandmonitoring.delivery.service.IDeliveryWorkflowService.class);
        ReflectionTestUtils.setField(results, "inspectionCorrections", correctionPolicy);
        ReflectionTestUtils.setField(results, "evidenceHandoff", handoff);
        ReflectionTestUtils.setField(results, "deliveryWorkflow", delivery);
        when(resultRepo.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(resultRepo.save(any())).thenAnswer(call -> {
            com.ondemandmonitoring.mission.domain.MissionResult result = call.getArgument(0); result.setId("result");
            when(resultRepo.findByMissionId(mission.getId())).thenReturn(Optional.of(result));
            when(resultRepo.findByMissionIds(List.of(mission.getId()))).thenReturn(List.of(result));
            when(resultRepo.findById("result")).thenReturn(Optional.of(result));
            when(resultRepo.findMissionIdByResultId("result")).thenReturn(Optional.of(mission.getId())); return result;
        });
        org.springframework.test.util.ReflectionTestUtils.setField(missionService, "missionResultService", results);
        org.springframework.test.util.ReflectionTestUtils.setField(missionService, "checklistExecutionService", checklist);
        ReflectionTestUtils.setField(policy, "deviceAssignments", missionDeviceAssignmentRepository);
        deviceAssignment.setStatus(MissionDeviceAssignmentStatus.IN_PROGRESS);
        // The operator owns the reporting checklist; the inspector owns final acceptance.
        var operator = crew.stream().filter(entry -> entry.getAssignedRole() == MissionStaffRole.OPERATOR).findFirst().orElseThrow();
        var checklistActor = operator;
        when(authenticatedUserResolver.getCurrentUser()).thenReturn(checklistActor.getStaff());
        when(authenticatedUserResolver.getCurrentUserId()).thenReturn(checklistActor.getStaff().getId());
        var update = new com.ondemandmonitoring.mission.dto.request.ChecklistExecutionUpdateRequest(); update.setExpectedVersion(0L);
        update.setExecutionStatus(com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus.COMPLETED);
        update.setAssessmentStatus(com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus.NOT_ASSESSED);
        checklist.update(mission.getId(), execution.getId(), update);
        assertThat(mission.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
        deviceAssignment.setStatus(MissionDeviceAssignmentStatus.POSTFLIGHT_CHECKING);
        var maintainer = crew.stream().filter(entry -> entry.getAssignedRole() == MissionStaffRole.MAINTAINER).findFirst().orElseThrow();
        when(authenticatedUserResolver.getCurrentUser()).thenReturn(maintainer.getStaff());
        // Actual postflight service path; result must not exist before Inspector acceptance.
        missionService.updatePostFlightStatus(mission.getId(), DeviceStatus.AVAILABLE, "Inspection passed");
        assertThat(mission.getStatus()).isEqualTo(MissionStatus.IN_PROGRESS);
        assertThat(deviceAssignment.getReleasedAt()).isNull(); verify(resultRepo, never()).save(any());
        var inspector = crew.stream().filter(entry -> entry.getAssignedRole() == MissionStaffRole.INSPECTOR).findFirst().orElseThrow();
        when(authenticatedUserResolver.getCurrentUser()).thenReturn(inspector.getStaff());
        when(authenticatedUserResolver.getCurrentUserId()).thenReturn(inspector.getStaff().getId());
        var assessment = new com.ondemandmonitoring.mission.dto.request.ChecklistExecutionUpdateRequest();
        assessment.setExpectedVersion(1L);
        assessment.setExecutionStatus(com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus.COMPLETED);
        assessment.setAssessmentStatus(com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus.NON_COMPLIANT);
        assessment.setAssessmentNote("Evidence needs correction");
        checklist.update(mission.getId(), execution.getId(), assessment);
        assertThat(policy.canCompleteMission(mission.getId())).isTrue();
        assertThatThrownBy(() -> missionService.completeMission(mission.getId()))
                .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                .isEqualTo(ErrorCode.CHECKLIST_NOT_READY);
        verify(resultRepo, never()).save(any());
        assertThat(deviceAssignment.getReleasedAt()).isNull();
        assessment.setExpectedVersion(2L);
        assessment.setAssessmentStatus(com.ondemandmonitoring.mission.enums.ChecklistAssessmentStatus.COMPLIANT);
        assessment.setAssessmentNote("Corrected evidence verified");
        checklist.update(mission.getId(), execution.getId(), assessment);
        missionService.completeMission(mission.getId());
        var result = resultRepo.findByMissionId(mission.getId()).orElseThrow();
        assertThat(result.getApprovalStatus()).isEqualTo(com.ondemandmonitoring.mission.enums.MissionResultApprovalStatus.DRAFT);
        assertThat(result.getSubmittedAt()).isNull(); assertThat(deviceAssignment.getReleasedAt()).isNotNull();
        assertThat(crew).allMatch(entry -> "MISSION_COMPLETE".equals(entry.getReleaseReason()));
        assertThat(replaced.getReleaseReason()).isEqualTo("REPLACED");
        results.upsert(mission.getId(), new com.ondemandmonitoring.mission.dto.request.MissionResultRequest());
        when(authenticatedUserResolver.getCurrentUser()).thenReturn(operator.getStaff());
        assertThatThrownBy(() -> results.upsert(mission.getId(), new com.ondemandmonitoring.mission.dto.request.MissionResultRequest()))
                .isInstanceOf(ApiException.class);
        assertThat(result.getApprovalStatus()).isEqualTo(com.ondemandmonitoring.mission.enums.MissionResultApprovalStatus.APPROVED);
        assertThat(result.isInspectorConfirmed()).isTrue();
        verify(delivery).publishInspectedResults(order.getId());
        // The retired manager approval route must not be used by the current inspection workflow.
        assertThatThrownBy(() -> results.approve(result.getId(), new com.ondemandmonitoring.mission.dto.request.MissionResultReviewRequest()))
                .isInstanceOf(ApiException.class).extracting(e -> ((ApiException)e).getErrorCode())
                .isEqualTo(ErrorCode.ACCESS_DENIED);
        assertThat(order.getOrderStatus()).isEqualTo(com.ondemandmonitoring.order.enums.OrderStatus.COMPLETED);
        assertThat(mission.getStatus()).isEqualTo(MissionStatus.COMPLETED);
    }

    private MissionDeviceAssignment currentDevice(Mission mission, Device device, MissionDeviceAssignmentStatus status) {
        var assignment = new MissionDeviceAssignment(); assignment.setId("device-assignment-" + mission.getId());
        assignment.setMission(mission); assignment.setDevice(device); assignment.setIsCurrent(true);
        assignment.setDeviceRole(com.ondemandmonitoring.mission.enums.DeviceRole.MAIN);
        assignment.setCheckupStatus(com.ondemandmonitoring.mission.enums.MissionDeviceCheckStatus.PASSED);
        assignment.setStatus(status);
        when(missionDeviceAssignmentRepository.findFirstByMissionIdOrderByCreatedAtDesc(mission.getId())).thenReturn(Optional.of(assignment));
        when(missionDeviceAssignmentRepository.findAllByMissionIdAndIsCurrentTrueOrderByCreatedAtDesc(mission.getId())).thenReturn(List.of(assignment));
        when(missionDeviceAssignmentRepository.findByMissionId(mission.getId())).thenReturn(List.of(assignment));
        when(missionDeviceAssignmentRepository.findByMissionIdAndDeviceIdAndIsCurrentTrue(mission.getId(), device.getId())).thenReturn(Optional.of(assignment));
        return assignment;
    }

    private List<MissionStaffAssignment> readyForHandover(Mission mission) {
        var crew = java.util.stream.Stream.of(MissionStaffRole.PILOT, MissionStaffRole.OPERATOR,
                MissionStaffRole.MAINTAINER, MissionStaffRole.INSPECTOR)
                .map(role -> staffAssignment(mission, role.name(), role, "ACCEPTED")).toList();
        when(missionStaffAssignmentRepository.findByMissionId(mission.getId())).thenReturn(crew);
        for (var actor : crew) {
            when(missionStaffAssignmentRepository.findAllByMissionIdAndStaffIdAndIsCurrentTrueOrderByAssignedAtDesc(
                    mission.getId(), actor.getStaff().getId())).thenReturn(List.of(actor));
        }
        var device = currentDevice(mission, buildDevice("READY", DeviceStatus.PREFLIGHT), MissionDeviceAssignmentStatus.READY_TO_FLY);
        var preflight = new PersistedPreDeviceCheck(); preflight.setMissionDeviceAssignment(device);
        preflight.setStatus(com.ondemandmonitoring.devicecheck.enums.PreDeviceCheckStatus.PASSED);
        var item = new com.ondemandmonitoring.devicecheck.domain.PersistedPreDeviceCheckItem();
        item.setRequired(true); item.setCheckType("device_connection");
        item.setStatus(com.ondemandmonitoring.devicecheck.enums.PreDeviceItemStatus.PASSED);
        preflight.getItems().add(item);
        when(preDeviceCheckRepository.findByMissionIdOrderByCreatedAtDesc(mission.getId())).thenReturn(List.of(preflight));
        return crew;
    }

    private MissionDeviceAssignment readyToStart(Mission mission) {
        readyForHandover(mission);
        var handover = new com.ondemandmonitoring.mission.domain.ControlHandover(); handover.setStatus("CONFIRMED");
        when(controlHandoverRepository.findTopByStaffAssignment_Mission_IdAndStatusOrderByConfirmedAtDesc(mission.getId(), "CONFIRMED"))
                .thenReturn(Optional.of(handover));
        var weather = new MissionWeatherCheck(); weather.setCheckedAt(Instant.now()); weather.setSafeToFly(true);
        weather.setInspectorAccepted(true);
        when(missionWeatherCheckRepository.findFirstByMissionIdOrderByCreatedAtDesc(mission.getId())).thenReturn(Optional.of(weather));
        return missionDeviceAssignmentRepository.findAllByMissionIdAndIsCurrentTrueOrderByCreatedAtDesc(mission.getId()).getFirst();
    }

    private MissionStaffAssignment staffAssignment(Mission mission, String staffId, String status) {
        return staffAssignment(mission, staffId, MissionStaffRole.PILOT, status);
    }

    private MissionStaffAssignment staffAssignment(
            Mission mission,
            String staffId,
            MissionStaffRole role,
            String status) {
        MissionStaffAssignment assignment = new MissionStaffAssignment();
        assignment.setMission(mission);
        User staff = new User();
        staff.setId(staffId);
        staff.setIsActive(true);
        assignment.setStaff(staff);
        assignment.setAssignedRole(role);
        assignment.setResponseStatus(MissionStaffAssignmentStatus.valueOf(status));
        assignment.setIsCurrent(true);
        return assignment;
    }

    private Device buildDevice(String code, DeviceStatus status) {
        Device d = new Device();
        d.setId(code + "-id");
        d.setDeviceCode(code);
        d.setStatus(status);
        return d;
    }
}
