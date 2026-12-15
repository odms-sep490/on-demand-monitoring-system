package com.ondemandmonitoring.devicecheck.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.devicecheck.domain.DeviceCheckGroup;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckPhase;
import com.ondemandmonitoring.devicecheck.repository.DeviceCheckCriterionRepository;
import com.ondemandmonitoring.devicecheck.repository.DeviceCheckGroupRepository;
import com.ondemandmonitoring.devicecheck.service.DeviceCheckCatalog;
import com.ondemandmonitoring.devicecheck.service.IDeviceCheckCriterionAdminService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/device-check-groups")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminDeviceCheckGroupController {
    private final DeviceCheckGroupRepository groups;
    private final DeviceCheckCriterionRepository criteria;
    private final IDeviceCheckCriterionAdminService criterionService;

    public record Name(@NotBlank @Size(max = 80) String name) {}
    public record Rename(@NotBlank @Size(max = 80) String oldName, @NotBlank @Size(max = 80) String name) {}

    @GetMapping
    @Transactional(readOnly = true)
    public ApiResponse<List<String>> list(@RequestParam DeviceCheckPhase phase) {
        return ApiResponse.ok(names(phase));
    }

    @PostMapping
    @Transactional
    public ApiResponse<String> create(@RequestParam DeviceCheckPhase phase, @Valid @RequestBody Name request) {
        String name = request.name().strip();
        requireAvailable(phase, name);
        saveGroup(phase, name);
        return ApiResponse.ok(name);
    }

    @PutMapping
    @Transactional
    public ApiResponse<String> rename(@RequestParam DeviceCheckPhase phase, @Valid @RequestBody Rename request) {
        String oldName = request.oldName().strip();
        String name = request.name().strip();
        if (!names(phase).contains(oldName)) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        if (oldName.equals(name)) return ApiResponse.ok(name);
        if (!oldName.equalsIgnoreCase(name)) requireAvailable(phase, name);
        var existing = groups.findByPhase(phase).stream().filter(group -> oldName.equals(group.getName())).findFirst();
        if (existing.isPresent()) existing.get().setName(name);
        else saveGroup(phase, name);
        criteria.findByPhaseOrderBySortOrderAscCreatedAtAsc(phase).stream()
                .filter(criterion -> oldName.equals(criterion.getCategory()))
                .forEach(criterion -> criterion.setCategory(name));
        return ApiResponse.ok(name);
    }

    @DeleteMapping
    @Transactional
    public ApiResponse<Void> delete(@RequestParam DeviceCheckPhase phase, @RequestParam String name) {
        if (DeviceCheckCatalog.DEFAULT_CATEGORY.equalsIgnoreCase(name)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Không thể xóa nhóm mặc định.");
        }
        var rows = criteria.findByPhaseOrderBySortOrderAscCreatedAtAsc(phase);
        var toDelete = rows.stream()
                .filter(criterion -> name.equals(criterion.getCategory()))
                .toList();
        if (toDelete.stream().anyMatch(criterion -> criterion.isActive())
                && rows.stream().noneMatch(criterion -> criterion.isActive() && !name.equals(criterion.getCategory()))) {
            throw new ApiException(ErrorCode.DEVICE_CHECK_LAST_ACTIVE_CRITERION);
        }
        toDelete.forEach(criterion -> criterionService.delete(criterion.getId()));
        groups.findByPhase(phase).stream().filter(group -> name.equals(group.getName())).findFirst()
                .ifPresent(groups::delete);
        return ApiResponse.ok("Đã xóa nhóm", null);
    }

    private List<String> names(DeviceCheckPhase phase) {
        var names = new TreeSet<String>();
        groups.findByPhase(phase).forEach(group -> names.add(group.getName()));
        criteria.findByPhaseOrderBySortOrderAscCreatedAtAsc(phase).forEach(criterion -> {
            if (criterion.getCategory() != null && !criterion.getCategory().isBlank()) {
                names.add(criterion.getCategory());
            }
        });
        return names.stream().filter(name -> !DeviceCheckCatalog.DEFAULT_CATEGORY.equalsIgnoreCase(name)).toList();
    }

    private void requireAvailable(DeviceCheckPhase phase, String name) {
        if (DeviceCheckCatalog.DEFAULT_CATEGORY.equalsIgnoreCase(name) ||
                names(phase).stream().anyMatch(name::equalsIgnoreCase)) {
            throw new ApiException(ErrorCode.RESOURCE_ALREADY_EXISTS, "Tên nhóm đã tồn tại.");
        }
    }

    private void saveGroup(DeviceCheckPhase phase, String name) {
        var group = new DeviceCheckGroup();
        group.setPhase(phase);
        group.setName(name);
        groups.save(group);
    }
}
