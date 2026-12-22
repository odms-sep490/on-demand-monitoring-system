package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

public final class AdminServiceConfig {
  private AdminServiceConfig() {}

  public record Type(String code, String nameVi, String nameEn, boolean active) {}
  public record Source(String id, String name, boolean active, long version) {}
  public record Cell(@NotBlank String typeCode, @NotNull UUID serviceId,
      @NotNull Compatibility compatibility, @Min(0) @Max(9999) int displayOrder,
      @NotNull @Size(max=1000) String guidanceVi, @NotNull @Size(max=1000) String guidanceEn,
      @NotNull @Size(max=500) String reasonVi, @NotNull @Size(max=500) String reasonEn) {}
  public record Combination(@NotNull UUID a, @NotNull UUID b, @NotNull Action action,
      @NotBlank @Size(max=500) String messageVi, @NotBlank @Size(max=500) String messageEn,
      @NotNull Boolean active) {}
  public record Edit(@NotNull UUID id, @Size(max=255) String catalogServiceId,
      @NotBlank @Size(max=150) String nameVi, @NotBlank @Size(max=150) String nameEn,
      @NotBlank @Size(max=1000) String descriptionVi, @NotBlank @Size(max=1000) String descriptionEn,
      @NotNull Boolean active) {}
  public record Options(UUID defaultServiceId, @NotNull Limits limits,
      @NotNull Boolean allowCustom, @NotNull Boolean allowBulk,
      @NotNull Boolean checklistAdvice, @NotNull Boolean outputAdvice, @NotNull Boolean allowPhotos) {}
  public record Command(@Positive long expectedVersion, @Positive long catalogVersion,
      @NotNull @Size(max=5000) List<@NotNull @Valid Cell> cells,
      @NotNull @Size(max=500) List<@NotNull @Valid Edit> profiles,
      @NotNull @Size(max=1000) List<@NotNull @Valid Combination> rules,
      @Valid Options settings, String previewToken) {}
  public record Change(String key, Object before, Object after) {}
  public record Audit(long version, String actorId, String changedAt, int changeCount) {}
  public record View(long catalogVersion, int objectLimit, List<Type> types, List<Source> sources,
      Settings settings, List<Profile> profiles, List<Cell> cells, List<Combination> rules,
      List<Audit> history) {}
  public record Result(View config, List<Change> changes, String previewToken) {}
}
