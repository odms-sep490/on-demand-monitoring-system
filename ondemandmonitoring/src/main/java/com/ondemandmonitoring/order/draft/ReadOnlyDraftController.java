package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/order-drafts")
@ConditionalOnExpression("!${odms.objects.wizard-enabled:false} and ${odms.objects.scope-read-enabled:false} and ${odms.object-services.read-enabled:false}")
@PreAuthorize("hasRole('CUSTOMER')")
public class ReadOnlyDraftController {
  private final OrderDraftService service;

  @GetMapping
  public ApiResponse<List<OrderDraft.Summary>> list() {
    return ApiResponse.ok(service.list());
  }

  @GetMapping("/{id}")
  public ApiResponse<OrderDraft> get(@PathVariable UUID id) {
    return ApiResponse.ok(service.get(id));
  }
}
