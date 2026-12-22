package com.ondemandmonitoring.review.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.util.GeoReader;
import com.ondemandmonitoring.review.domain.ReviewRegionPolicy;
import com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class OperatingAreaController {
    private final ReviewRegionPolicyRepository repository;

    public record Input(@NotBlank @Size(max = 160) String name, boolean active,
                        @NotNull Map<String, Object> geometry, Long minMonitoringAreaM2, Long maxMonitoringAreaM2) {}
    public record Area(String id, String name, boolean active, Map<String, Object> geometry, Long minMonitoringAreaM2, Long maxMonitoringAreaM2) {}

    @GetMapping("/api/customer/operating-areas")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional(readOnly = true)
    public ApiResponse<List<Area>> activeAreas() {
        return ApiResponse.ok(repository.findAllByActiveTrueOrderByPriorityDescCodeAsc().stream()
                .map(OperatingAreaController::toArea).toList());
    }

    @GetMapping("/api/admin/config/operating-areas")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public ApiResponse<List<Area>> allAreas() {
        return ApiResponse.ok(repository.findAll(org.springframework.data.domain.Sort.by("name")).stream()
                .map(OperatingAreaController::toArea).toList());
    }

    @PostMapping("/api/admin/config/operating-areas")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<Area> create(@Valid @RequestBody Input input) {
        var area = new ReviewRegionPolicy();
        area.setCode("OPERATING_AREA_" + UUID.randomUUID());
        area.setBusinessTimeZone("Asia/Ho_Chi_Minh");
        area.setMaxAltitudeM(120);
        area.setLongRouteM(20_000);
        area.setTightDeadlineDays(2);
        return ApiResponse.ok(save(area, input));
    }

    @PutMapping("/api/admin/config/operating-areas/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<Area> update(@PathVariable String id, @Valid @RequestBody Input input) {
        var area = repository.findById(id)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        return ApiResponse.ok(save(area, input));
    }

    private Area save(ReviewRegionPolicy area, Input input) {
        var polygon = GeoReader.readPolygonFromCoverageArea(input.geometry());
        if (polygon == null || polygon.isEmpty() || !polygon.isValid() || polygon.getNumInteriorRing() != 0
                || polygon.getCoordinates().length > 1001
                || java.util.Arrays.stream(polygon.getCoordinates()).anyMatch(c ->
                        !Double.isFinite(c.x) || !Double.isFinite(c.y) || Math.abs(c.x) > 180 || Math.abs(c.y) > 90)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Ranh giới phải là đa giác hợp lệ, không tự cắt.");
        }
        long min = input.minMonitoringAreaM2() == null ? area.getMinMonitoringAreaM2() : input.minMonitoringAreaM2();
        long max = input.maxMonitoringAreaM2() == null ? area.getMaxMonitoringAreaM2() : input.maxMonitoringAreaM2();
        if (min <= 0 || max <= min) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Diện tích tối thiểu phải dương và nhỏ hơn tối đa.");
        }
        area.setMinMonitoringAreaM2(min);
        area.setMaxMonitoringAreaM2(max);
        area.setName(input.name().strip());
        area.setActive(input.active());
        area.setServiceArea(polygon);
        return toArea(repository.save(area));
    }

    private static Area toArea(ReviewRegionPolicy area) {
        return new Area(area.getId(), area.getName(), area.isActive(), GeoReader.toCoverageArea(area.getServiceArea()),
                area.getMinMonitoringAreaM2(), area.getMaxMonitoringAreaM2());
    }
}
