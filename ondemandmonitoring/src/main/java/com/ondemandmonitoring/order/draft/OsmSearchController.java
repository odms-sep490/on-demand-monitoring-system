package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
@PreAuthorize("hasRole('CUSTOMER')")
@RequestMapping("/api/order-drafts/{id}/object-searches")
public class OsmSearchController {
  private final OsmSearch search;

  @PostMapping
  public ApiResponse<OsmSearch.Page> start(
      @PathVariable UUID id, @RequestParam(defaultValue = "false") boolean refresh) {
    return ApiResponse.ok(search.start(id, refresh));
  }

  @GetMapping("/{job}")
  public ApiResponse<OsmSearch.Page> poll(
      @PathVariable UUID id,
      @PathVariable UUID job,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "") String type,
      @RequestParam(defaultValue = "") String text,
      @RequestParam(defaultValue = "false") boolean minor) {
    return ApiResponse.ok(search.poll(id, job, page, type, text, minor));
  }

  @DeleteMapping("/{job}")
  public ApiResponse<Boolean> stop(@PathVariable UUID id, @PathVariable UUID job) {
    search.cancel(id, job);
    return ApiResponse.ok(true);
  }

  @PostMapping("/{job}/select")
  public ApiResponse<OrderDraft> select(
      @PathVariable UUID id,
      @PathVariable UUID job,
      @RequestParam String key,
      @RequestParam long version,
      @RequestParam(defaultValue = "false") boolean english,
      @RequestParam(defaultValue = "false") boolean clip) {
    return ApiResponse.ok(search.select(id, job, key, version, english, clip));
  }
}
