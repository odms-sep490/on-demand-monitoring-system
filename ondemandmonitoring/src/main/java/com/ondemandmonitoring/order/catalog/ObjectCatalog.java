package com.ondemandmonitoring.order.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;

public record ObjectCatalog(
    long version,
    List<ObjectType> types,
    List<Field> fields,
    List<Mapping> mappings,
    List<Relation> relations,
    Limits settings) {

  public static final String CODE = "[A-Z][A-Z0-9_]{1,47}";

  public enum Kind {
    TEXT,
    LONG_TEXT,
    INTEGER,
    DECIMAL,
    SINGLE,
    MULTIPLE,
    BOOLEAN,
    DATE
  }

  public enum Decision {
    ALLOW,
    CONFIRM,
    DENY
  }

  public enum Rule {
    BUILDING,
    CONSTRUCTION,
    INDUSTRIAL,
    SPORTS,
    PARKING,
    GREEN_SPACE,
    FOREST,
    AGRICULTURE,
    WATER,
    LAND,
    INFRASTRUCTURE
  }

  public record Binding(
      @NotNull @Pattern(regexp = CODE) String fieldCode, @NotNull Boolean required) {}

  public record ObjectType(
      @NotNull @Pattern(regexp = CODE) String code,
      @NotBlank @Size(max = 150) String nameVi,
      @NotBlank @Size(max = 150) String nameEn,
      @NotNull @Size(max = 1000) String descriptionVi,
      @NotNull @Size(max = 1000) String descriptionEn,
      @NotBlank @Size(max = 32) String icon,
      @NotNull @Pattern(regexp = "#[0-9a-fA-F]{6}") String color,
      @NotNull @Min(0) @Max(9999) Integer displayOrder,
      @NotNull Boolean active,
      @NotNull Boolean allowManual,
      @NotNull @Min(0) @Max(1000000) BigDecimal minAreaM2,
      @NotNull @Min(0) @Max(1000000) BigDecimal warnAreaM2,
      @NotNull @Size(max = 30) List<@NotNull @Valid Binding> fields) {}

  public record Option(
      @NotNull @Pattern(regexp = CODE) String code,
      @NotBlank @Size(max = 150) String nameVi,
      @NotBlank @Size(max = 150) String nameEn) {}

  public record Field(
      @NotNull @Pattern(regexp = CODE) String code,
      @NotBlank @Size(max = 150) String nameVi,
      @NotBlank @Size(max = 150) String nameEn,
      @NotNull @Size(max = 500) String hintVi,
      @NotNull @Size(max = 500) String hintEn,
      @NotNull Kind kind,
      @NotNull @Size(max = 20) String unit,
      @Digits(integer = 12, fraction = 6) BigDecimal minimum,
      @Digits(integer = 12, fraction = 6) BigDecimal maximum,
      @NotNull @Size(max = 50) List<@NotNull @Valid Option> options,
      @NotNull Boolean active) {}

  public record Mapping(
      @NotNull Rule ruleCode,
      @NotNull @Pattern(regexp = CODE) String typeCode,
      @NotNull @Min(0) @Max(9999) Integer priority,
      @NotNull Boolean active) {}

  public record Relation(
      @NotNull @Pattern(regexp = CODE) String parentCode,
      @NotNull @Pattern(regexp = CODE) String childCode,
      @NotNull Decision decision) {}

  public record Rules(
      @NotNull @Size(max = 11) List<@NotNull @Valid Mapping> mappings,
      @NotNull @Size(max = 1000) List<@NotNull @Valid Relation> relations) {}

  public record Limits(
      @NotNull Boolean osmEnabled,
      @Min(1) @Max(99) int partial,
      @Min(1) @Max(99) int almost,
      @Min(1) @Max(100) int coverage,
      @Min(1) @Max(99) int notice,
      @Min(1) @Max(99) int confirm,
      @Min(1) @Max(99) int duplicate,
      @Min(1) @Max(50) int objectLimit,
      @Min(1) @Max(50) int warnAt,
      @Min(1) @Max(100) int manualMin,
      @Min(1) @Max(10) int photosPerObject,
      @Min(1) @Max(100) int photosPerOrder,
      @Min(1) @Max(15) int photoMb,
      @Min(10) @Max(300) int totalMb,
      @Min(1) @Max(30) int fieldsPerType) {
    /** Computes the 80% warning threshold from the configured per-order object limit. */
    public static int autoWarnAt(int objectLimit) {
      return Math.max(1, objectLimit * 80 / 100);
    }

    public Limits withAutoWarnAt() {
      return new Limits(
          osmEnabled,
          partial,
          almost,
          coverage,
          notice,
          confirm,
          duplicate,
          objectLimit,
          autoWarnAt(objectLimit),
          manualMin,
          photosPerObject,
          photosPerOrder,
          photoMb,
          totalMb,
          fieldsPerType);
    }
  }

  // Customer projection excludes inactive definitions, dangling bindings and internal recognition
  // rules.
  public record Selection(
      long version, List<ObjectType> types, List<Field> fields, Limits settings) {}
}
