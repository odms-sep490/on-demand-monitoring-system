package com.ondemandmonitoring.order.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MonitoringAreaController {
    private final MonitoringAreaService service;

    public record Input(Map<String,Object> coverageArea) {}

    @PostMapping("/api/orders/area-validation")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<MonitoringAreaService.Result> validate(@RequestBody Input input) {
        return ApiResponse.ok(service.preview(input.coverageArea()));
    }
}
