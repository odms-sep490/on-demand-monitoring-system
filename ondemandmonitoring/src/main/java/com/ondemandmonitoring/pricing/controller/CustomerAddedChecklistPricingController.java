package com.ondemandmonitoring.pricing.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.pricing.dto.CustomerAddedChecklistPricingConfig;
import com.ondemandmonitoring.pricing.service.CustomerAddedChecklistPricingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/pricing/customer-added-checklists")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class CustomerAddedChecklistPricingController {
    private final CustomerAddedChecklistPricingService pricing;

    @GetMapping
    public ApiResponse<CustomerAddedChecklistPricingConfig.Settings> get() {
        return ApiResponse.ok(pricing.get());
    }

    @PutMapping
    public ApiResponse<CustomerAddedChecklistPricingConfig.Settings> update(
            @Valid @RequestBody CustomerAddedChecklistPricingConfig.Update request) {
        return ApiResponse.ok("Additional checklist pricing saved", pricing.update(request));
    }
}
