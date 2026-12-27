package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.order.draft.ChecklistDraftService.*;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/order-drafts/{id}/checklists/draft")
@PreAuthorize("hasRole('CUSTOMER')")
@RequiredArgsConstructor
@ConditionalOnProperty(name={"odms.objects.wizard-enabled","odms.object-services.read-enabled",
    "odms.object-services.draft-enabled","odms.object-checklists.enabled",
    "odms.object-checklists.draft-enabled"},havingValue="true")
public class ChecklistDraftController {
  private final ChecklistDraftService service;
  @GetMapping("/history") public ApiResponse<java.util.List<Point>> history(@PathVariable UUID id) {
    return ApiResponse.ok(service.history(id));
  }
  @GetMapping public ApiResponse<View> read(@PathVariable UUID id) {
    return ApiResponse.ok(service.read(id));
  }
  @PostMapping("/preview") public ApiResponse<View> preview(@PathVariable UUID id,@Valid @RequestBody Command command) {
    return ApiResponse.ok(service.preview(id,command));
  }
  @PutMapping public ApiResponse<View> save(@PathVariable UUID id,@Valid @RequestBody Command command) {
    return ApiResponse.ok(service.save(id,command));
  }
  @PostMapping("/reopen-services") public ApiResponse<OrderDraft> reopenServices(@PathVariable UUID id, @RequestParam long version) {
    return ApiResponse.ok(service.reopenServices(id, version));
  }
}
