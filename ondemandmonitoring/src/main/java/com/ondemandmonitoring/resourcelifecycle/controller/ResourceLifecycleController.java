package com.ondemandmonitoring.resourcelifecycle.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.DroneHealthResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.OverviewResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.PolicyActionRequest;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.PolicyImpactPreview;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.PolicyRequest;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.PolicyResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.PolicyVersionResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.ResourceIssuesResponse;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.StaffWorkloadResponse;
import com.ondemandmonitoring.resourcelifecycle.repository.ResourceMaintenanceCycleRepository;
import com.ondemandmonitoring.resourcelifecycle.repository.ResourcePolicyRepository;
import com.ondemandmonitoring.resourcelifecycle.service.DroneHealthService;
import com.ondemandmonitoring.resourcelifecycle.service.ResourceAlertService;
import com.ondemandmonitoring.resourcelifecycle.service.ResourceIssueService;
import com.ondemandmonitoring.resourcelifecycle.service.ResourcePolicyService;
import com.ondemandmonitoring.resourcelifecycle.service.WorkforceWorkloadService;
import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Thin REST controller for Smart Workforce & Drone Lifecycle Management.
 * Delegates all domain logic to focused lifecycle services.
 */
@RestController
@RequestMapping("/api/resource-lifecycle")
@RequiredArgsConstructor
public class ResourceLifecycleController {

    private final DroneHealthService droneHealthService;
    private final WorkforceWorkloadService workforceWorkloadService;
    private final ResourcePolicyService policyService;
    private final ResourceAlertService alertService;
    private final ResourceMaintenanceCycleRepository cycleRepository;
    private final ResourcePolicyRepository policyRepository;
    private final ResourceIssueService issueService;

    @GetMapping("/overview")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<OverviewResponse>> overview() {
        List<DroneHealthResponse> drones = droneHealthService.listAllDroneHealth();
        List<StaffWorkloadResponse> staff = workforceWorkloadService.listAllStaffWorkloads();

        int healthyDrones = (int) drones.stream().filter(d -> "HEALTHY".equals(d.maintenanceStatus()) && !d.blocked()).count();
        int warningDrones = (int) drones.stream().filter(d -> "MAINTENANCE_DUE_SOON".equals(d.maintenanceStatus()) || "MONITOR".equals(d.maintenanceStatus())).count();
        int blockedDrones = (int) drones.stream().filter(DroneHealthResponse::blocked).count();
        int unknownDrones = (int) drones.stream().filter(d -> "UNKNOWN".equals(d.maintenanceStatus())).count();

        int warningStaff = (int) staff.stream().filter(s -> "WARNING".equals(s.workloadStatus())).count();
        int blockedStaff = (int) staff.stream().filter(StaffWorkloadResponse::blocked).count();

        OverviewResponse summary = new OverviewResponse(
                drones.size(),
                healthyDrones,
                warningDrones,
                blockedDrones,
                unknownDrones,
                staff.size(),
                warningStaff,
                blockedStaff,
                (int) alertService.countOpenAlerts(),
                (int) cycleRepository.countByCheckpointAtIsNull(),
                (int) policyRepository.countByActiveTrue(),
                DroneHealthService.BATTERY_UNSUPPORTED_NOTE);

        return ResponseEntity.ok(ApiResponse.ok("Resource lifecycle overview loaded", summary));
    }

    @GetMapping("/issues")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<ResourceIssuesResponse>> issues() {
        return ResponseEntity.ok(ApiResponse.ok("Resource issues loaded", issueService.list()));
    }

    @GetMapping("/drones")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER','STAFF')")
    public ResponseEntity<ApiResponse<List<DroneHealthResponse>>> listDrones() {
        return ResponseEntity.ok(ApiResponse.ok("Drone health list loaded", droneHealthService.listAllDroneHealth()));
    }

    @GetMapping("/staff")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<List<StaffWorkloadResponse>>> listStaff(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(
                "Staff workloads loaded",
                workforceWorkloadService.listAllStaffWorkloads(date)));
    }

    @GetMapping("/policies")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<List<PolicyResponse>>> listPolicies(
            @RequestParam(required = false) String family) {
        return ResponseEntity.ok(ApiResponse.ok("Policies loaded", policyService.listPolicies(family)));
    }

    @PostMapping("/policies")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<PolicyResponse>> createPolicy(@Valid @RequestBody PolicyRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("Policy created", policyService.createPolicy(request)));
    }

    @GetMapping("/policies/{policyId}/versions")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<List<PolicyVersionResponse>>> listPolicyVersions(@PathVariable UUID policyId) {
        return ResponseEntity.ok(ApiResponse.ok("Policy versions loaded", policyService.listVersions(policyId)));
    }

    @PostMapping("/policies/{policyId}/preview")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<PolicyImpactPreview>> previewPolicy(@PathVariable UUID policyId) {
        return ResponseEntity.ok(ApiResponse.ok("Policy impact previewed", policyService.previewImpact(policyId)));
    }

    @PostMapping("/policies/{policyId}/activate")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<PolicyResponse>> activatePolicy(
            @PathVariable UUID policyId,
            @Valid @RequestBody PolicyActionRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("Policy activated", policyService.activatePolicy(policyId, request)));
    }

    @PostMapping("/policies/{policyId}/deactivate")
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<PolicyResponse>> deactivatePolicy(
            @PathVariable UUID policyId,
            @Valid @RequestBody PolicyActionRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("Policy deactivated", policyService.deactivatePolicy(policyId, request)));
    }
}
