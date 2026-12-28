package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.api.ApiResponse;
import org.springframework.core.env.Environment;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ObjectServiceFeatures {
  public record Flags(boolean admin, boolean draft, boolean read, boolean review, boolean submit) {}

  private final Flags flags;

  public ObjectServiceFeatures(Environment env) {
    flags = resolve(env);
  }

  static Flags resolve(Environment env) {
    boolean wizard = env.getProperty("odms.objects.wizard-enabled", Boolean.class, false);
    boolean history = env.getProperty("odms.objects.scope-read-enabled", Boolean.class, false);
    boolean admin = env.getProperty("odms.objects.admin-enabled", Boolean.class, false)
        && enabled(env, "admin");
    boolean read = (wizard || history) && enabled(env, "read");
    if (enabled(env, "submit"))
      throw new IllegalStateException("Multi-service submission is not available");
    return new Flags(admin, wizard && read && enabled(env, "draft"), read,
        read && enabled(env, "review"), false);
  }

  private static boolean enabled(Environment env, String name) {
    return env.getProperty("odms.object-services." + name + "-enabled", Boolean.class, false);
  }

  @GetMapping("/api/monitoring-objects/service-features")
  @PreAuthorize("hasAnyRole('CUSTOMER','ADMIN','MANAGER')")
  public ApiResponse<Flags> features() {
    return ApiResponse.ok(flags);
  }
}
