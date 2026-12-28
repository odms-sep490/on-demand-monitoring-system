package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.order.objectservice.AdminServiceConfig.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnExpression("${odms.objects.admin-enabled:false} and ${odms.object-services.admin-enabled:false}")
@RequestMapping("/api/admin/monitoring-objects/service-config")
@PreAuthorize("hasRole('ADMIN')")
public class AdminServiceConfigController {
  private final AdminServiceConfigService service;

  @GetMapping
  public ApiResponse<View> get() {
    return ApiResponse.ok(service.get());
  }

  @PutMapping
  public ApiResponse<Result> save(@RequestParam(defaultValue = "false") boolean preview,
      @Valid @RequestBody Command command) {
    return ApiResponse.ok(service.change(command, preview));
  }
}
