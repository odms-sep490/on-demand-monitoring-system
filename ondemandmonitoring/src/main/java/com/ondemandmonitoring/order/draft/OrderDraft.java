package com.ondemandmonitoring.order.draft;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.CustomRequest;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.PairReason;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;

public record OrderDraft(UUID id, long version, Instant updatedAt, Instant expiresAt, Body body) {
  public enum Step {
    OBJECTS,
    READY, SERVICES, SERVICES_READY
  }

  public enum Shape {
    POLYGON,
    RECTANGLE,
    CIRCLE,
    WHOLE_AREA
  }

  public record Area(
      @NotNull Map<String, Object> coverageArea,
      @NotNull Shape coverageAreaShape,
      @Size(min = 2, max = 2) List<@NotNull Double> coverageAreaCenter,
      @PositiveOrZero double radiusM,
      @NotBlank @Size(max = 1000) String address) {}

  public record Answer(boolean unknown, Object value) {}

  public record Item(
      @NotNull UUID id,
      @NotBlank String typeCode,
      @NotNull @Size(max = 150) String name,
      @NotNull @Size(max = 1000) String description,
      @NotNull Shape shape,
      Map<String, Object> geometry,
      @NotNull @Size(max = 30) Map<String, @NotNull Answer> answers,
      UUID parentId,
      Boolean aggregate,
      UUID splitFrom,
      @Size(max = 10) List<@NotNull UUID> referenceIds) {
    public Item {
      // Older clients omit this checkbox on a newly drawn, independent object.
      aggregate = Boolean.TRUE.equals(aggregate);
      if (referenceIds == null) referenceIds = List.of();
    }

    public Item(
        UUID id,
        String typeCode,
        String name,
        String description,
        Shape shape,
        Map<String, Object> geometry,
        Map<String, Answer> answers,
        UUID parentId,
        boolean aggregate,
        UUID splitFrom) {
      this(
          id,
          typeCode,
          name,
          description,
          shape,
          geometry,
          answers,
          parentId,
          aggregate,
          splitFrom,
          List.of());
    }

    public Item(
        UUID id,
        String typeCode,
        String name,
        String description,
        Shape shape,
        Map<String, Object> geometry,
        Map<String, Answer> answers) {
      this(id, typeCode, name, description, shape, geometry, answers, null, false, null);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Body(
      @NotNull Step step,
      @Positive long catalogVersion,
      @NotNull @Valid Area area,
      @NotNull @Size(max = 50) List<@Valid @NotNull Item> objects,
      @Size(max = 1225)
          Map<@Pattern(regexp = "[a-f0-9]{64}") String, @NotBlank @Size(max = 500) String>
              reasons,
      Integer schemaVersion,
      @Positive Long serviceConfigVersion,
      @Size(max=100) List<@NotNull @Valid Application> serviceApplications,
      @Size(max=20) List<@NotNull @Valid CustomRequest> customServiceRequests,
      @Size(max=450) List<@NotNull @Valid PairReason> pairReasons) {
    public Body {
      if (reasons == null) reasons = Map.of();
    }

    public Body(Step step, long catalogVersion, Area area, List<Item> objects) {
      this(step, catalogVersion, area, objects, Map.of());
    }

    public Body(Step step, long catalogVersion, Area area, List<Item> objects, Map<String,String> reasons) {
      this(step, catalogVersion, area, objects, reasons, null, null, null, null, null);
    }

    public boolean v2() {
      return Integer.valueOf(2).equals(schemaVersion);
    }

    public Body withObjects(Step next, List<Item> items, Map<String,String> validReasons) {
      return new Body(next, catalogVersion, area, items, validReasons, schemaVersion,
          serviceConfigVersion, serviceApplications, customServiceRequests, pairReasons);
    }
  }

  public record Save(
      @NotNull UUID id,
      @NotNull @PositiveOrZero Long version,
      @Valid @NotNull Body body,
      UUID convertId) {
    public Save(UUID id, Long version, Body body) {
      this(id, version, body, null);
    }
  }

  public record Summary(
      UUID id, long version, Instant updatedAt, Instant expiresAt, String address, int count,
      int schemaVersion) {}
}
