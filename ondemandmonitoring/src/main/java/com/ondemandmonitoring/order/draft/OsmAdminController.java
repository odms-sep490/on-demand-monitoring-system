package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.admin-enabled", havingValue = "true")
@PreAuthorize("hasRole('ADMIN')")
@RequestMapping("/api/admin/monitoring-objects/map")
public class OsmAdminController {
  private final OsmSearch search;

  @GetMapping
  public ApiResponse<Map<String, Object>> health() {
    return ApiResponse.ok(search.health());
  }

  @PostMapping
  public ApiResponse<OsmSearch.Page> prepare(
      @RequestParam String code,
      @RequestParam(defaultValue = "false") boolean refresh,
      @RequestParam(required = false) Double lat,
      @RequestParam(required = false) Double lon) {
    return ApiResponse.ok(search.prepare(code, refresh, lat, lon));
  }

  @GetMapping("/{job}")
  public ApiResponse<OsmSearch.Page> poll(@PathVariable UUID job) {
    return ApiResponse.ok(search.poll(null, job, 0, null, "", true));
  }
}
