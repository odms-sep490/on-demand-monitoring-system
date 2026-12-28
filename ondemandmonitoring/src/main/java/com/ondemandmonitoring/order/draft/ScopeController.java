package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.order.dto.request.OrderCreateRequest;
import com.ondemandmonitoring.order.dto.response.OrderCreateResponse;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/orders/{order}/scope-revisions")
@ConditionalOnExpression(
    "${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false}")
@PreAuthorize(
    "hasAnyRole('CUSTOMER','MANAGER','STAFF') and @orderAuthorizationService.canViewOrder(#order)")
public class ScopeController {
  private final ScopeRepository scopes;
  private final ScopePhotoStore photos;

  @GetMapping
  public ApiResponse<List<ScopeRepository.Entry>> history(@PathVariable String order) {
    return ApiResponse.ok(scopes.history(order));
  }

  @GetMapping("/{revision}")
  public ApiResponse<ScopeRepository.Snapshot> detail(
      @PathVariable String order, @PathVariable UUID revision) {
    return ApiResponse.ok(scopes.read(order, revision));
  }

  @GetMapping("/{revision}/compare/{base}")
  public ApiResponse<ScopeRepository.Changes> compare(
      @PathVariable String order, @PathVariable UUID revision, @PathVariable UUID base) {
    return ApiResponse.ok(
        ScopeRepository.diff(scopes.read(order, base).body(), scopes.read(order, revision).body()));
  }

  @GetMapping("/{revision}/references/{file}")
  public ResponseEntity<byte[]> view(
      @PathVariable String order, @PathVariable UUID revision, @PathVariable UUID file) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.IMAGE_JPEG)
        .body(photos.view(order, revision, file));
  }
}

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
class ScopeSubmitController {
  private final ScopeSubmission submission;

  @PostMapping("/api/order-drafts/{id}/submit")
  @PreAuthorize("hasRole('CUSTOMER')")
  public ApiResponse<OrderCreateResponse> submit(
      @PathVariable UUID id,
      @RequestParam long version,
      @RequestParam UUID requestId,
      @Valid @RequestBody OrderCreateRequest order) {
    return ApiResponse.ok(submission.submit(id, version, requestId, order));
  }
}
