package com.ondemandmonitoring.order.catalog;

import com.ondemandmonitoring.common.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
public class CustomerObjectCatalogController {
  private final ObjectCatalogService service;

  @GetMapping("/api/monitoring-objects/catalog")
  @PreAuthorize("hasRole('CUSTOMER')")
  public ApiResponse<ObjectCatalog.Selection> catalog() {
    return ApiResponse.ok(service.selection());
  }
}
