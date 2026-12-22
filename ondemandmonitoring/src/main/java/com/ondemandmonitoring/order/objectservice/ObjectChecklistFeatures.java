package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.api.ApiResponse;
import org.springframework.core.env.Environment;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public configuration, never an authorization decision. Writes stay on the V1/V2 endpoints. */
@RestController
public class ObjectChecklistFeatures {
  public record Flags(
      int contractVersion, boolean enabled, boolean draft, boolean bulk, boolean poi,
      boolean review, boolean ai, boolean writeV3, boolean submit,
      ChecklistContract.Limits limits) {}

  private final Flags flags;

  public ObjectChecklistFeatures(Environment env) {
    flags = resolve(env);
  }

  public static Flags resolve(Environment env) {
    var base = ObjectServiceFeatures.resolve(env);
    boolean enabled = flag(env, "enabled") && base.read();
    boolean draft = enabled && base.draft() && flag(env, "draft-enabled");
    boolean review = enabled && base.review() && flag(env, "review-enabled");
    return new Flags(3, enabled, draft, draft && flag(env, "bulk-enabled"),
        draft && flag(env, "poi-enabled"), review, review && flag(env, "ai-enabled"),
        draft, false, ChecklistContract.LIMITS);
  }

  private static boolean flag(Environment env, String key) {
    return env.getProperty("odms.object-checklists." + key, Boolean.class, false);
  }

  @GetMapping("/api/monitoring-objects/checklist-features")
  @PreAuthorize("hasAnyRole('CUSTOMER','ADMIN','MANAGER')")
  public ApiResponse<Flags> features() {
    return ApiResponse.ok(flags);
  }
}
