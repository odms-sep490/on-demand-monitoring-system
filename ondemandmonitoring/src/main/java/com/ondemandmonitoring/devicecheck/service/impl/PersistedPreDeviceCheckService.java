package com.ondemandmonitoring.devicecheck.service.impl;

import com.ondemandmonitoring.devicecheck.service.PreflightDeviceAvailability;
import com.ondemandmonitoring.devicecheck.service.IPersistedPreDeviceCheckService;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.devicecheck.domain.PersistedPreDeviceCheck;
import com.ondemandmonitoring.devicecheck.domain.PersistedPreDeviceCheckItem;
import com.ondemandmonitoring.devicecheck.dto.request.PreDeviceCheckItemUpdateRequest;
import com.ondemandmonitoring.devicecheck.dto.response.PersistedPreDeviceCheckResponse;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckPhase;
import com.ondemandmonitoring.devicecheck.enums.PreDeviceCheckLevel;
import com.ondemandmonitoring.devicecheck.enums.PreDeviceCheckStatus;
import com.ondemandmonitoring.devicecheck.service.DeviceCheckCatalog;
import com.ondemandmonitoring.devicecheck.enums.PreDeviceCheckType;
import com.ondemandmonitoring.devicecheck.enums.PreDeviceItemStatus;
import com.ondemandmonitoring.devicecheck.enums.PreflightCheckSource;
import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.domain.DeviceTelemetry;
import com.ondemandmonitoring.device.enums.DeviceStatus;
import com.ondemandmonitoring.device.repository.DeviceTelemetryRepository;
import com.ondemandmonitoring.mission.enums.FlightPermitStatus;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import com.ondemandmonitoring.weather.domain.MissionWeatherCheck;
import com.ondemandmonitoring.weather.repository.MissionWeatherCheckRepository;
import com.ondemandmonitoring.devicecheck.repository.PersistedPreDeviceCheckRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.mission.enums.DeviceRole;
import com.ondemandmonitoring.mission.enums.MissionDeviceAssignmentStatus;
import com.ondemandmonitoring.mission.enums.MissionDeviceCheckStatus;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.ondemandmonitoring.mission.service.impl.MissionRuntimeGate.requireOperationalCommandsAllowed;

@Service
@RequiredArgsConstructor
public class PersistedPreDeviceCheckService implements IPersistedPreDeviceCheckService {
    @org.springframework.beans.factory.annotation.Autowired
    @lombok.experimental.NonFinal
    private com.ondemandmonitoring.devicecheck.service.BatteryCheckSettingsService batteryCheckSettings;


    private static final long START_IDEMPOTENCY_WINDOW_SECONDS = 30;
    private static final double DEFAULT_MIN_PREFLIGHT_BATTERY_PERCENT = 30.0;
    private static final Set<PreDeviceCheckType> REMOVED_CHECKS = Set.of(
            PreDeviceCheckType.AIRSPACE_PERMISSION,
            PreDeviceCheckType.FLIGHT_VISIBILITY,
            PreDeviceCheckType.TAKEOFF_AREA,
            PreDeviceCheckType.LANDING_AREA,
            PreDeviceCheckType.SATELLITE_SIGNAL,
            PreDeviceCheckType.POSITIONING_HEALTH,
            PreDeviceCheckType.COMPASS_HEALTH,
            PreDeviceCheckType.IMU_HEALTH,
            PreDeviceCheckType.HOME_POSITION,
            PreDeviceCheckType.ALTITUDE_SENSOR,
            PreDeviceCheckType.SYSTEM_SELF_CHECK,
            PreDeviceCheckType.CONNECTION_FAILSAFE,
            PreDeviceCheckType.RETURN_TO_HOME,
            PreDeviceCheckType.LOW_BATTERY_PROTECTION,
            PreDeviceCheckType.FLIGHT_GEOFENCE,
            PreDeviceCheckType.EMERGENCY_LANDING,
            PreDeviceCheckType.FLIGHT_ROUTE,
            PreDeviceCheckType.FLIGHT_LIMITS,
            PreDeviceCheckType.MISSION_ENERGY,
            PreDeviceCheckType.LANDING_DESTINATION,
            PreDeviceCheckType.RENTAL_BOOKING,
            PreDeviceCheckType.AIRCRAFT_PERMISSION,
            PreDeviceCheckType.AIRCRAFT_HANDOVER,
            PreDeviceCheckType.MAINTENANCE_STATUS,
            PreDeviceCheckType.MANAGEMENT_CONNECTION,
            PreDeviceCheckType.WEATHER_CONDITIONS,
            PreDeviceCheckType.MEDIA_STORAGE);

    /** Built-in catalogue used to seed admin criteria and as fallback before any criterion is stored. */
    public static final List<PreDeviceCheckType> DEFAULT_CHECKS = Arrays.stream(PreDeviceCheckType.values())
            .filter(check -> !REMOVED_CHECKS.contains(check))
            .toList();
    private static final Set<String> IGNORED_CHECK_TYPES = Set.of(
            "GAZEBO", "LOCAL_POSITION", "MODULES", "motor_esc_health",
            "satellite_signal", "positioning_health", "compass_health",
            "imu_health", "home_position", "altitude_sensor",
            "system_self_check", "connection_failsafe", "return_to_home",
            "low_battery_protection", "flight_geofence", "emergency_landing",
            "flight_route", "flight_limits", "mission_energy", "landing_destination",
            "rental_booking", "aircraft_permission", "aircraft_handover",
            "maintenance_status", "management_connection", "media_storage",
            "weather_conditions", "airspace_permission", "flight_visibility",
            "takeoff_area", "landing_area");
    private static final Set<String> CONNECTION_MANUAL_FALLBACK_TYPES = Set.of(
            "aircraft_connection", "command_link", "flight_controller",
            "aircraft_readiness", "monitoring_connection");

    public static boolean isActiveCheckType(String checkType) {
        return !IGNORED_CHECK_TYPES.contains(checkType);
    }

    private final PersistedPreDeviceCheckRepository runRepository;
    private final MissionRepository missionRepository;
    private final MissionDeviceAssignmentRepository missionDeviceAssignmentRepository;
    private final DeviceTelemetryRepository telemetryRepository;
    private final AuthenticatedUserResolver authenticatedUserResolver;
    private final MissionWeatherCheckRepository weatherCheckRepository;
    /** Optional so unit tests and slim contexts work without the maintenance module; lazy to avoid cycles. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.ondemandmonitoring.device.maintenance.service.MaintenanceWorkflowService maintenanceWorkflowService;
    private DeviceCheckCatalog catalog = new DeviceCheckCatalog(null) {
        @Override
        public List<Criterion> activeCriteria(DeviceCheckPhase phase) { return defaults(phase); }
    };

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCatalog(DeviceCheckCatalog catalog) {
        if (catalog != null) this.catalog = catalog;
    }

    @Transactional
    @Override
    @PreAuthorize("@missionAuthorizationService.canOperatePayload(#missionId)")
    public PersistedPreDeviceCheckResponse start(String missionId) { return start(missionId, null); }

    @Transactional
    @Override
    @PreAuthorize("@missionAuthorizationService.canOperatePayload(#missionId)")
    public PersistedPreDeviceCheckResponse start(String missionId, String deviceId) {
        Mission mission = missionRepository.findByIdForUpdate(missionId)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.MISSION_NOT_FOUND,
                        "Mission not found: " + missionId));
        requireOperationalCommandsAllowed(mission);
        if (mission.getStatus() != MissionStatus.PENDING_CONFIRMATION) {
            throw new ApiException(ErrorCode.MISSION_STATUS_INVALID,
                    "Preflight inspection requires staff-confirmation stage after payment.");
        }

        MissionDeviceAssignment assignment = missionDeviceAssignmentRepository
                .findAllByMissionIdAndIsCurrentTrueOrderByCreatedAtDesc(missionId)
                .stream()
                .filter(candidate -> deviceId == null ? candidate.getDeviceRole() == DeviceRole.MAIN : candidate.getDevice() != null && deviceId.equals(candidate.getDevice().getId()))
                .filter(candidate -> candidate.getReleasedAt() == null
                        && candidate.getDevice() != null
                        && Boolean.TRUE.equals(candidate.getIsCurrent()))
                .findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND,
                        "No current assigned drone matches this preflight request."));
        PreflightDeviceAvailability.requireReady(assignment.getDevice());
        if (assignment.getStatus() != MissionDeviceAssignmentStatus.CONNECTED
                && assignment.getStatus() != MissionDeviceAssignmentStatus.ASSIGNED
                && assignment.getStatus() != MissionDeviceAssignmentStatus.CONNECTION_LOST
                && assignment.getStatus() != MissionDeviceAssignmentStatus.PREFLIGHT_CHECKING
                && assignment.getStatus() != MissionDeviceAssignmentStatus.READY_TO_FLY
                && assignment.getStatus() != MissionDeviceAssignmentStatus.FAILED) {
            throw new ApiException(ErrorCode.MISSION_STATUS_INVALID,
                    "The assigned device is not eligible for preflight inspection.");
        }
        assignment.setStatus(MissionDeviceAssignmentStatus.PREFLIGHT_CHECKING);
        assignment.setCheckupStatus(MissionDeviceCheckStatus.CHECKING);

        PersistedPreDeviceCheck activeRun = runRepository
                .findByMissionIdOrderByCreatedAtDesc(missionId).stream()
                .filter(run -> run.getMissionDeviceAssignment() != null
                        && assignment.getId().equals(run.getMissionDeviceAssignment().getId())).findFirst()
                .filter(run -> run.getStatus() == PreDeviceCheckStatus.CHECKING
                        && run.getStartedAt() != null
                        && run.getStartedAt().isAfter(
                                Instant.now().minusSeconds(START_IDEMPOTENCY_WINDOW_SECONDS))
                        && run.getMissionDeviceAssignment() != null
                        && assignment.getId().equals(run.getMissionDeviceAssignment().getId()))
                .orElse(null);
        if (activeRun != null) {
            return PersistedPreDeviceCheckResponse.from(activeRun);
        }

        PersistedPreDeviceCheck run = new PersistedPreDeviceCheck();
        run.setMission(mission);
        run.setStatus(PreDeviceCheckStatus.CHECKING);
        List<DeviceCheckCatalog.Criterion> criteria = catalog.activeCriteria(DeviceCheckPhase.PRE);
        if (criteria.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "No active preflight criteria are configured.");
        }
        run.setTotalChecks(criteria.size());
        run.setPassedChecks(0);
        run.setFailedChecks(0);
        run.setStartedAt(Instant.now());

        run.setMissionDeviceAssignment(assignment);

        for (DeviceCheckCatalog.Criterion definition : criteria) {
            PersistedPreDeviceCheckItem item = new PersistedPreDeviceCheckItem();
            item.setPreDeviceCheck(run);
            item.setCheckType(definition.code());
            item.setCheckName(definition.name());
            item.setCheckLevel(definition.required() ? PreDeviceCheckLevel.CRITICAL : PreDeviceCheckLevel.WARNING);
            item.setDescription(definition.description());
            item.setCategory(definition.category());
            item.setRequired(definition.required());
            item.setSource(definition.source());
            if (definition.builtIn().isPresent()) {
                evaluateAvailableEvidence(item, definition.builtIn().get(), mission, assignment);
            } else {
                item.setStatus(PreDeviceItemStatus.PENDING);
                item.setMessage("Chờ người vận hành xác nhận");
            }
            run.getItems().add(item);
        }

        refreshRunStatus(run);
        return PersistedPreDeviceCheckResponse.from(runRepository.save(run));
    }

    @Transactional(readOnly = true)
    @Override
    @PreAuthorize("@missionAuthorizationService.canViewMission(#missionId)")
    public List<PersistedPreDeviceCheckResponse> history(String missionId) {
        ensureMission(missionId);

        return runRepository.findByMissionIdOrderByCreatedAtDesc(missionId)
                .stream()
                .map(PersistedPreDeviceCheckResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    @Override
    @PreAuthorize("@missionAuthorizationService.canViewMission(#missionId)")
    public PersistedPreDeviceCheckResponse current(String missionId) {
        ensureMission(missionId);

        return runRepository.findFirstByMissionIdOrderByCreatedAtDesc(missionId)
                .map(PersistedPreDeviceCheckResponse::from)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    @Override
    @PreAuthorize("@missionAuthorizationService.canViewMission(#missionId)")
    public PersistedPreDeviceCheckResponse current(String missionId, String deviceId) {
        if (deviceId == null) return current(missionId);
        ensureMission(missionId);
        // Historical results remain readable after the assignment is released.
        return runRepository.findByMissionIdOrderByCreatedAtDesc(missionId).stream()
                .filter(run -> run.getMissionDeviceAssignment() != null
                        && run.getMissionDeviceAssignment().getDevice() != null
                        && deviceId.equals(run.getMissionDeviceAssignment().getDevice().getId()))
                .findFirst().map(PersistedPreDeviceCheckResponse::from).orElse(null);
    }

    @Transactional
    @Override
    public void refreshFlightPermitCheck(String missionId) {
        Mission mission = missionRepository.findByIdForUpdate(missionId)
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        runRepository.findFirstByMissionIdOrderByCreatedAtDesc(missionId)
                .ifPresent(latest -> {
                    if (latest.getStatus() == PreDeviceCheckStatus.CANCELLED) return;
                    PersistedPreDeviceCheck run = runRepository.findByIdForUpdate(latest.getId())
                            .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND,
                                    "Preflight check not found: " + latest.getId()));
                    run.getItems().stream()
                            .filter(item -> PreDeviceCheckType.AIRSPACE_PERMISSION.code()
                                    .equals(item.getCheckType()))
                            .findFirst()
                            .ifPresent(item -> {
                                item.setCheckedAt(Instant.now());
                                evaluateAvailableEvidence(item, PreDeviceCheckType.AIRSPACE_PERMISSION,
                                        mission, run.getMissionDeviceAssignment());
                                refreshRunStatus(run);
                                runRepository.save(run);
                            });
                });
    }

    @Transactional(readOnly = true)
    @Override
    @PreAuthorize("@deviceCheckAuthorizationService.canViewPreCheck(#id)")
    public PersistedPreDeviceCheckResponse get(String id) {
        return PersistedPreDeviceCheckResponse.from(runRepository.findById(id)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "Preflight check not found: " + id)));
    }

    @Transactional
    @Override
    @PreAuthorize("@deviceCheckAuthorizationService.canInspectPreCheck(#id)")
    public PersistedPreDeviceCheckResponse update(String id, String type, PreDeviceCheckItemUpdateRequest request) {
        // Mission precedes the run lock, matching completion serialization.
        PersistedPreDeviceCheck existing = runRepository.findById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Preflight check not found: " + id));
        Mission mission = missionRepository.findByIdForUpdate(existing.getMission().getId())
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        requireOperationalCommandsAllowed(mission);
        PersistedPreDeviceCheck run = runRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "Preflight check not found: " + id));

        PreflightDeviceAvailability.requireReady(run.getMissionDeviceAssignment() == null
                ? null : run.getMissionDeviceAssignment().getDevice());
        PersistedPreDeviceCheckItem item = run.getItems().stream()
                .filter(candidate -> type.equals(candidate.getCheckType()))
                .findFirst()
                .orElseThrow(() -> new ApiException(
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "Unknown check type: " + type));

        // Checked while holding the Mission/run locks, including concurrent tabs.
        if (Boolean.TRUE.equals(request.getOnlyIfPending()) && item.getStatus() != PreDeviceItemStatus.PENDING) {
            return PersistedPreDeviceCheckResponse.from(run);
        }
        if (isTerminal(item.getStatus()) && !isTerminal(request.getStatus())) {
            return PersistedPreDeviceCheckResponse.from(run);
        }

        boolean mediaFallback = PreDeviceCheckType.MEDIA_STORAGE.code().equals(item.getCheckType())
                && (item.getStatus() == PreDeviceItemStatus.FAILED
                || item.getStatus() == PreDeviceItemStatus.UNKNOWN
                );
        boolean batteryFallback = PreDeviceCheckType.BATTERY_HEALTH.code().equals(item.getCheckType());
        boolean connectionFallback = CONNECTION_MANUAL_FALLBACK_TYPES.contains(item.getCheckType());
        if (item.getSource() != PreflightCheckSource.MANUAL
                && !mediaFallback && !batteryFallback && !connectionFallback) {
            throw new ApiException(ErrorCode.ACCESS_DENIED,
                    "Only manual inspection items can be confirmed by the operator");
        }
        if (batteryFallback) {
            if (request.getStatus() != PreDeviceItemStatus.PASSED) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "Submit the measured battery level for automatic threshold evaluation");
            }
            double percent = parseBatteryPercent(request.getMeasuredValue());
            Device batteryDevice = run.getMissionDeviceAssignment() == null
                    ? null : run.getMissionDeviceAssignment().getDevice();
            evaluateManualBattery(item, batteryDevice, percent);
            item.setCheckedAt(Instant.now());
            item.setCheckedBy(authenticatedUserResolver.getCurrentUserId());
            refreshRunStatus(run);
            if (run.getStatus() != PreDeviceCheckStatus.CHECKING) {
                run.setCompletedAt(Instant.now());
            }
            return PersistedPreDeviceCheckResponse.from(run);
        }
        if (request.getStatus() != PreDeviceItemStatus.PASSED
                && request.getStatus() != PreDeviceItemStatus.FAILED
                && request.getStatus() != PreDeviceItemStatus.NOT_APPLICABLE) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Manual inspection result must be PASSED, FAILED or NOT_APPLICABLE");
        }
        if (request.getStatus() == PreDeviceItemStatus.FAILED
                && (request.getMessage() == null || request.getMessage().isBlank())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "A failure reason is required for a failed manual inspection");
        }
        if (request.getStatus() == PreDeviceItemStatus.NOT_APPLICABLE && Boolean.TRUE.equals(item.getRequired())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "A required inspection cannot be marked not applicable");
        }

        PreDeviceItemStatus previousStatus = item.getStatus();
        item.setStatus(request.getStatus());
        item.setMessage(request.getMessage());
        item.setMeasuredValue(request.getMeasuredValue());
        item.setCheckedAt(Instant.now());
        item.setCheckedBy(authenticatedUserResolver.getCurrentUserId());

        refreshRunStatus(run);

        if (run.getStatus() != PreDeviceCheckStatus.CHECKING) {
            run.setCompletedAt(Instant.now());
        }

        if (request.getStatus() != PreDeviceItemStatus.FAILED && previousStatus == PreDeviceItemStatus.FAILED) {
            cancelMaintenanceTicketIfCorrected(run);
        }

        return PersistedPreDeviceCheckResponse.from(run);
    }

    /**
     * A mistaken "failed" mark that the pilot corrects must not leave the drone locked. When no item of this
     * run is FAILED any more and the pilot has not requested a drone replacement (which confirms a real
     * fault), the unclaimed ticket the preflight opened is cancelled and the drone unlocked.
     */
    private void cancelMaintenanceTicketIfCorrected(PersistedPreDeviceCheck run) {
        var assignment = run.getMissionDeviceAssignment();
        Device device = assignment == null ? null : assignment.getDevice();
        if (maintenanceWorkflowService == null || device == null) return;
        if (assignment.getReplacementRequestedAt() != null) return;
        boolean stillFailing = run.getItems().stream().anyMatch(i -> i.getStatus() == PreDeviceItemStatus.FAILED);
        if (stillFailing) return;
        maintenanceWorkflowService.cancelPreflightFailureTicket(device, authenticatedUserResolver.getCurrentUser(),
                "Phi công đã sửa kết quả kiểm tra trước bay thành đạt");
    }

    /** Internal evidence path used by trusted backend probes; intentionally not exposed by a controller. */
    @Transactional
    @Override
    public PersistedPreDeviceCheckResponse recordSystemResult(
            String id, String type, PreDeviceItemStatus status, String message) {
        PersistedPreDeviceCheck run = runRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Preflight check not found: " + id));
        PreflightDeviceAvailability.requireReady(run.getMissionDeviceAssignment() == null
                ? null : run.getMissionDeviceAssignment().getDevice());
        PersistedPreDeviceCheckItem item = run.getItems().stream()
                .filter(candidate -> type.equals(candidate.getCheckType())).findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Unknown check type: " + type));
        if (item.getSource() == PreflightCheckSource.MANUAL) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Manual inspections require operator confirmation");
        }
        item.setStatus(status);
        item.setMessage(message);
        item.setCheckedAt(Instant.now());
        refreshRunStatus(run);
        return PersistedPreDeviceCheckResponse.from(run);
    }

    @Transactional
    @Override
    @PreAuthorize("@deviceCheckAuthorizationService.canInspectPreCheck(#id)")
    public PersistedPreDeviceCheckResponse recheck(String id, String type) {
        PersistedPreDeviceCheck run = runRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Preflight check not found: " + id));
        PreflightDeviceAvailability.requireReady(run.getMissionDeviceAssignment() == null
                ? null : run.getMissionDeviceAssignment().getDevice());
        PersistedPreDeviceCheckItem item = run.getItems().stream()
                .filter(candidate -> type.equals(candidate.getCheckType())).findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Unknown check type: " + type));
        if (!PreDeviceCheckType.BATTERY_HEALTH.code().equals(type)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "This check does not support an individual retry");
        }
        if (item.getSource() == PreflightCheckSource.MANUAL) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Battery level must be entered manually for this preflight check");
        }
        MissionDeviceAssignment assignment = run.getMissionDeviceAssignment();
        DeviceTelemetry telemetry = assignment == null ? null : telemetryRepository
                .findTopByMissionDeviceAssignmentIdOrderByRecordedAtDesc(assignment.getId()).orElse(null);
        clearEvidence(item);
        Instant now = Instant.now();
        if (telemetry != null && telemetry.getRecordedAt() != null
                && telemetry.getRecordedAt().isBefore(now.minusSeconds(10))) {
            item.setStatus(PreDeviceItemStatus.FAILED);
            item.setMessage("Không đạt: dữ liệu pin từ Gazebo không còn hợp lệ");
            item.setErrorCode("BATTERY_TELEMETRY_INVALID");
            item.setMeasuredValue(telemetry.getBatteryPercent() == null
                    ? telemetry.getRecordedAt().toString()
                    : telemetry.getBatteryPercent() + "%");
        } else {
            evaluateBattery(item, assignment == null ? null : assignment.getDevice(), telemetry);
        }
        item.setCheckedAt(now);
        refreshRunStatus(run);
        return PersistedPreDeviceCheckResponse.from(run);
    }

    private boolean isTerminal(PreDeviceItemStatus status) {
        return status == PreDeviceItemStatus.PASSED || status == PreDeviceItemStatus.FAILED
                || status == PreDeviceItemStatus.NOT_APPLICABLE;
    }

    private void refreshRunStatus(PersistedPreDeviceCheck run) {
        List<PersistedPreDeviceCheckItem> activeItems = run.getItems().stream()
                .filter(i -> isActiveCheckType(i.getCheckType())).toList();
        int passed = (int) activeItems.stream().filter(i -> i.getStatus() == PreDeviceItemStatus.PASSED
                || i.getStatus() == PreDeviceItemStatus.NOT_APPLICABLE).count();
        int failed = (int) activeItems.stream().filter(i -> i.getStatus() == PreDeviceItemStatus.FAILED).count();
        boolean hasFailedCheck = failed > 0;
        boolean allResolved = activeItems.stream().allMatch(i -> i.getStatus() == PreDeviceItemStatus.PASSED
                || i.getStatus() == PreDeviceItemStatus.WARNING || i.getStatus() == PreDeviceItemStatus.NOT_APPLICABLE);
        run.setTotalChecks(activeItems.size()); run.setPassedChecks(passed); run.setFailedChecks(failed);
        run.setStatus(hasFailedCheck ? PreDeviceCheckStatus.FAILED : allResolved ? PreDeviceCheckStatus.PASSED : PreDeviceCheckStatus.CHECKING);
        if (run.getStatus() != PreDeviceCheckStatus.CHECKING) run.setCompletedAt(Instant.now());

        MissionDeviceAssignment assignment = run.getMissionDeviceAssignment();
        if (assignment != null) {
            if (run.getStatus() == PreDeviceCheckStatus.CHECKING) {
                assignment.setStatus(MissionDeviceAssignmentStatus.PREFLIGHT_CHECKING);
                assignment.setCheckupStatus(MissionDeviceCheckStatus.CHECKING);
            } else if (run.getStatus() == PreDeviceCheckStatus.PASSED) {
                assignment.setStatus(MissionDeviceAssignmentStatus.READY_TO_FLY);
                assignment.setCheckupStatus(MissionDeviceCheckStatus.PASSED);
                assignment.setReplacementRequestedAt(null);
                assignment.setReplacementRequestReason(null);
                assignment.setReplacementRequestedBy(null);
            } else {
                assignment.setStatus(MissionDeviceAssignmentStatus.FAILED);
                assignment.setCheckupStatus(MissionDeviceCheckStatus.FAILED);
            }
        }
    }

    private void evaluateAvailableEvidence(PersistedPreDeviceCheckItem item, PreDeviceCheckType definition,
                                           Mission mission, MissionDeviceAssignment assignment) {
        if (definition.source() == PreflightCheckSource.MANUAL) {
            item.setStatus(PreDeviceItemStatus.PENDING);
            item.setMessage("Chờ người vận hành xác nhận");
            return;
        }
        Instant now = Instant.now();
        item.setCheckedAt(now);
        Device device = assignment == null ? null : assignment.getDevice();
        DeviceTelemetry telemetry = assignment == null ? null : telemetryRepository
                .findTopByMissionDeviceAssignmentIdOrderByRecordedAtDesc(assignment.getId()).orElse(null);

        switch (definition) {
            case AIRCRAFT_CONNECTION, MONITORING_CONNECTION -> {
                if (assignment == null) {
                    fail(item, "Nhiệm vụ chưa được phân công thiết bị", "DEVICE_ASSIGNMENT_MISSING");
                } else if (telemetry == null) {
                    unknown(item, "Chưa nhận được dữ liệu telemetry", "TELEMETRY_MISSING");
                } else if (telemetry.getRecordedAt().isBefore(now.minusSeconds(10))) {
                    fail(item, "Không đạt: dữ liệu telemetry không còn hợp lệ", "TELEMETRY_INVALID");
                    item.setMeasuredValue(telemetry.getRecordedAt().toString());
                } else if (!Boolean.TRUE.equals(telemetry.getConnected())) {
                    fail(item, "Thiết bị báo mất kết nối", "AIRCRAFT_DISCONNECTED");
                } else {
                    pass(item, "Kết nối đang hoạt động", telemetry.getRecordedAt().toString());
                }
            }
            case BATTERY_HEALTH -> evaluateBattery(item, device, telemetry);
            case WEATHER_CONDITIONS -> {
                MissionWeatherCheck weather = weatherCheckRepository
                        .findFirstByMissionIdOrderByCreatedAtDesc(mission.getId()).orElse(null);
                if (weather == null) unknown(item, "Chưa có kết quả đánh giá thời tiết", "WEATHER_DATA_MISSING");
                else if (weather.getCheckedAt().isBefore(now.minusSeconds(900))) {
                    fail(item, "Không đạt: kết quả thời tiết không còn hợp lệ", "WEATHER_DATA_INVALID");
                } else if (Boolean.TRUE.equals(weather.getSafeToFly())) {
                    pass(item, weather.getSummary(), "Gió " + weather.getWindSpeedMps() + " m/s; tầm nhìn " + weather.getVisibilityKm() + " km");
                } else {
                    pass(item, "Cảnh báo thời tiết (không chặn luồng): " + weather.getSummary(), "Gió " + weather.getWindSpeedMps() + " m/s; tầm nhìn " + weather.getVisibilityKm() + " km");
                }
            }
            case AIRSPACE_PERMISSION -> {
                if (mission.getFlightPermit() != null
                        && mission.getFlightPermit().getStatus() == FlightPermitStatus.APPROVED
                        && mission.getFlightPermit().getReusedFromMissionId() == null
                        && !mission.getFlightPermit().isReplacementRequired()
                        && mission.getFlightPermit().getDataUrl() != null
                        && !mission.getFlightPermit().getDataUrl().isBlank()) pass(item, "Giấy phép bay đã được xác nhận", null);
                else fail(item, "Giấy phép bay chưa được xác nhận", "FLIGHT_PERMISSION_REQUIRED");
            }
            case FLIGHT_ROUTE, FLIGHT_LIMITS, LANDING_DESTINATION -> {
                if (mission.getOrder() != null && mission.getOrder().getExecutionPlan().getStatus()
                        == com.ondemandmonitoring.order.enums.ExecutionPlanStatus.FINALIZED)
                    pass(item, "Kế hoạch bay đã được chốt", String.valueOf(mission.getOrder().getExecutionPlan().getRevision()));
                else unknown(item, "Chưa có kế hoạch bay đã chốt", "FLIGHT_PLAN_MISSING");
            }
            case RENTAL_BOOKING -> {
                OrderStatus status = mission.getOrder() == null ? null : mission.getOrder().getOrderStatus();
                if (status == OrderStatus.APPROVED || status == OrderStatus.IN_PROGRESS) pass(item, "Đơn thuê hợp lệ", status.name());
                else fail(item, "Đơn thuê không ở trạng thái được phép vận hành", "BOOKING_INVALID");
            }
            case AIRCRAFT_PERMISSION -> pass(item, "Người dùng đã được backend xác thực quyền vận hành", null);
            case MAINTENANCE_STATUS -> {
                if (device == null) unknown(item, "Không xác định được thiết bị", "DEVICE_MISSING");
                else if (device.getStatus() == DeviceStatus.MAINTENANCE || device.getStatus() == DeviceStatus.OUT_OF_SERVICE || device.getStatus() == DeviceStatus.OFFLINE)
                    fail(item, "Thiết bị không ở trạng thái khai thác", "DEVICE_UNAVAILABLE");
                else pass(item, "Thiết bị không bị khóa bảo trì", device.getStatus().name());
            }
            case MANAGEMENT_CONNECTION -> pass(item, "Hệ thống quản lý đang xử lý phiên kiểm tra", null);
            default -> unknown(item, "Nguồn dữ liệu hiện tại chưa đủ để xác minh", "EVIDENCE_UNAVAILABLE");
        }
    }

    private void evaluateBattery(PersistedPreDeviceCheckItem item, Device device, DeviceTelemetry telemetry) {
        if (telemetry == null || telemetry.getBatteryPercent() == null) {
            unknown(item, "Chưa có telemetry pin", "BATTERY_TELEMETRY_MISSING");
            return;
        }
        double threshold = batteryThreshold(device);
        item.setMeasuredValue(telemetry.getBatteryPercent() + "%");
        if (telemetry.getBatteryPercent() >= threshold) pass(item, "Pin đáp ứng ngưỡng của thiết bị", item.getMeasuredValue());
        else fail(item, "Pin thấp hơn ngưỡng vận hành", "BATTERY_BELOW_LIMIT");
    }

    private double parseBatteryPercent(String value) {
        try {
            double percent = Double.parseDouble(value == null ? "" : value.replace("%", "").trim());
            if (!Double.isFinite(percent) || percent < 0 || percent > 100) throw new NumberFormatException();
            return percent;
        } catch (NumberFormatException exception) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Phần trăm pin phải nằm trong khoảng 0 đến 100");
        }
    }

    private void evaluateManualBattery(PersistedPreDeviceCheckItem item, Device device, double percent) {
        item.setMeasuredValue(percent + "%");
        double threshold = batteryThreshold(device);
        int minimum = batteryCheckSettings == null ? 90 : batteryCheckSettings.current().getPreflightPercent();
        if (percent > minimum && percent >= threshold) {
            pass(item, "Pin đáp ứng ngưỡng kiểm tra và ngưỡng của thiết bị", item.getMeasuredValue());
        } else {
            fail(item, "Mức pin phải trên " + minimum + "% và đáp ứng ngưỡng của thiết bị", "BATTERY_BELOW_LIMIT");
        }
    }

    private double batteryThreshold(Device device) {
        Object configured = device == null
                || device.getDeviceModel() == null
                || device.getDeviceModel().getSpecsMetadata() == null
                ? null
                : device.getDeviceModel().getSpecsMetadata().get("minPreflightBatteryPercent");
        return configured instanceof Number number
                ? number.doubleValue()
                : DEFAULT_MIN_PREFLIGHT_BATTERY_PERCENT;
    }

    private void clearEvidence(PersistedPreDeviceCheckItem item) {
        item.setMeasuredValue(null); item.setMessage(null); item.setErrorCode(null); item.setCheckedBy(null);
    }

    private void pass(PersistedPreDeviceCheckItem item, String message, String measured) {
        item.setStatus(PreDeviceItemStatus.PASSED); item.setMessage(message); item.setMeasuredValue(measured);
    }
    private void fail(PersistedPreDeviceCheckItem item, String message, String code) {
        item.setStatus(PreDeviceItemStatus.FAILED); item.setMessage(message); item.setErrorCode(code);
    }
    private void unknown(PersistedPreDeviceCheckItem item, String message, String code) {
        item.setStatus(PreDeviceItemStatus.UNKNOWN); item.setMessage(message); item.setErrorCode(code);
    }

    private void ensureMission(String id) {
        if (!missionRepository.existsById(id)) {
            throw new ApiException(
                    ErrorCode.MISSION_NOT_FOUND,
                    "Mission not found: " + id);
        }
    }
}
