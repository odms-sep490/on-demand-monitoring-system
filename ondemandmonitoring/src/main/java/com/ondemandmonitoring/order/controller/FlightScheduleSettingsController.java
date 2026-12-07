package com.ondemandmonitoring.order.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.order.service.impl.FlightScheduleSettingsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class FlightScheduleSettingsController {
    private final FlightScheduleSettingsService settings;

    public record Response(int minimumNoticeDays) {}
    public record UpdateRequest(@NotNull @Min(1) @Max(365) Integer minimumNoticeDays) {}

    @GetMapping("/api/customer/flight-schedule-settings")
    public ApiResponse<Response> customerSettings() {
        return ApiResponse.ok(new Response(settings.minimumNoticeDays()));
    }

    @GetMapping("/api/admin/config/flight-schedule")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Response> adminSettings() {
        return customerSettings();
    }

    @PutMapping("/api/admin/config/flight-schedule")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Response> update(@Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok(new Response(settings.updateMinimumNoticeDays(request.minimumNoticeDays())));
    }
}
