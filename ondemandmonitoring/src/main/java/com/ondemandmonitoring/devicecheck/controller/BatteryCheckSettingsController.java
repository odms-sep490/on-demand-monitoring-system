package com.ondemandmonitoring.devicecheck.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.devicecheck.domain.BatteryCheckSettings;
import com.ondemandmonitoring.devicecheck.service.BatteryCheckSettingsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class BatteryCheckSettingsController {
    private final BatteryCheckSettingsService settings;

    public record Response(int preflightPercent, int postflightPercent) {
        static Response from(BatteryCheckSettings settings) {
            return new Response(settings.getPreflightPercent(), settings.getPostflightPercent());
        }
    }

    public record UpdateRequest(@NotNull @Min(0) @Max(99) Integer preflightPercent,
                                @NotNull @Min(0) @Max(100) Integer postflightPercent) {}

    @GetMapping("/api/device-check/battery-settings")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Response> get() {
        return ApiResponse.ok(Response.from(settings.current()));
    }

    @GetMapping("/api/admin/config/battery-check")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Response> getAdminSettings() {
        return get();
    }

    @PutMapping("/api/admin/config/battery-check")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Response> update(@Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok(Response.from(settings.update(request.preflightPercent(), request.postflightPercent())));
    }
}
