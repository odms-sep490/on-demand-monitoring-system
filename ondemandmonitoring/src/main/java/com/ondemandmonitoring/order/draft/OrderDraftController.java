package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/order-drafts")
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
@PreAuthorize("hasRole('CUSTOMER')")
public class OrderDraftController {
  private final OrderDraftService service;

  @PostMapping("/{id}/changes/preview")
  public ApiResponse<DraftRecovery.Impact> preview(@PathVariable UUID id,
      @Valid @RequestBody DraftRecovery.Change change) {
    return ApiResponse.ok(service.preview(id,change));
  }

  @PostMapping("/{id}/changes/apply")
  public ApiResponse<OrderDraft> apply(@PathVariable UUID id,
      @Valid @RequestBody DraftRecovery.Change change) {
    return ApiResponse.ok(service.apply(id,change));
  }

  @GetMapping("/{id}/recovery")
  public ApiResponse<Optional<DraftRecovery.Impact>> recovery(@PathVariable UUID id) {
    return ApiResponse.ok(service.recovery(id));
  }

  @GetMapping
  public ApiResponse<List<OrderDraft.Summary>> list() {
    return ApiResponse.ok(service.list());
  }

  @GetMapping("/{id}")
  public ApiResponse<OrderDraft> get(@PathVariable UUID id) {
    return ApiResponse.ok(service.get(id));
  }

  @GetMapping("/{id}/service-options")
  public ApiResponse<DraftServices.Options> options(@PathVariable UUID id,
      @RequestParam(required=false) Long version) {
    return ApiResponse.ok(service.options(id, version));
  }

  @PostMapping("/{id}/services/validate")
  public ApiResponse<com.ondemandmonitoring.order.objectservice.ObjectServiceContract.ValidationResult>
      validateServices(@PathVariable UUID id, @RequestParam long version,
          @Valid @RequestBody(required=false) OrderDraft.Body candidate) {
    return ApiResponse.ok(service.validateServices(id, version, candidate));
  }

  @PostMapping
  public ApiResponse<OrderDraft> save(@Valid @RequestBody OrderDraft.Save request) {
    return ApiResponse.ok(service.save(request));
  }

  @PostMapping("/{id}/objects/validate")
  public ApiResponse<DraftGeometry.Report> inspect(
      @PathVariable UUID id,
      @RequestParam long version,
      @RequestParam(required = false) UUID splitId,
      @RequestParam(defaultValue = "X") String axis,
      @RequestParam(defaultValue = "50") int percent) {
    return ApiResponse.ok(service.inspect(id, version, splitId, axis, percent));
  }

  @PostMapping("/sessions")
  public ApiResponse<OrderDraft> startSession(@Valid @RequestBody OrderDraft.Save request) {
    return ApiResponse.ok(service.startSession(request));
  }

  @PostMapping("/{id}/session/resume")
  public ApiResponse<Integer> resume(@PathVariable UUID id) {
    return ApiResponse.ok(service.resumeSession(id));
  }

  @PostMapping("/{id}/session")
  public ApiResponse<Boolean> session(@PathVariable UUID id,
      @RequestParam(defaultValue = "false") boolean leave) {
    return ApiResponse.ok(service.session(id, leave));
  }

  @DeleteMapping("/{id}")
  public ApiResponse<Boolean> discard(@PathVariable UUID id, @RequestParam long version) {
    service.discard(id, version);
    return ApiResponse.ok(true);
  }
}
