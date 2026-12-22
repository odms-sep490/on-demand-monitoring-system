package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.draft.OrderDraft.Item;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.CustomRequest;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.PairReason;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** V3 wire contract only. Do not bind to OrderDraft.Save before the V3 migration. */
public final class ChecklistContract {
  private ChecklistContract() {}

  public record Threshold(int warning, int max) {
    public Threshold {
      if (warning < 1 || warning > max) throw new IllegalArgumentException("Invalid threshold");
    }
  }

  public record Limits(
      Threshold itemsPerObject,
      Threshold itemsPerOrder,
      Threshold customPerObject,
      Threshold customPerOrder,
      Threshold sourcesPerOrder,
      Threshold groupsPerItem,
      Threshold pointsPerItem,
      Threshold pointsPerService,
      Threshold pointsPerObject,
      Threshold pointsPerOrder,
      Threshold lineVertices,
      Threshold polygonVertices,
      Threshold imagesPerItem,
      Threshold imagesPerObject,
      Threshold imagesPerOrder,
      Threshold videosPerItem,
      Threshold videosPerObject,
      Threshold videosPerOrder,
      Threshold secondsPerVideo,
      Threshold secondsPerOrder,
      Threshold referencesPerItem,
      Threshold referencesPerPoint,
      Threshold annotationsPerImage,
      int draftBytes,
      int referenceBytes,
      int totalReferenceBytes,
      int referencesPerOrder,
      int referencesPerObject,
      int referencesPerRequest,
      int objectsPerOrder,
      int servicesPerObject,
      int applicationsPerOrder,
      int customServicesPerObject,
      int customRequestsPerOrder) {}

  public static final Limits LIMITS = new Limits(
      new Threshold(20, 30), // itemsPerObject
      new Threshold(100, 150), // itemsPerOrder
      new Threshold(5, 10), // customPerObject
      new Threshold(20, 30), // customPerOrder
      new Threshold(300, 500), // sourcesPerOrder
      new Threshold(5, 10), // groupsPerItem
      new Threshold(4, 5), // pointsPerItem
      new Threshold(4, 5), // pointsPerService
      new Threshold(10, 15), // pointsPerObject
      new Threshold(100, 250), // pointsPerOrder
      new Threshold(30, 50), // lineVertices
      new Threshold(50, 100), // polygonVertices
      new Threshold(20, 50), // imagesPerItem
      new Threshold(80, 100), // imagesPerObject
      new Threshold(400, 500), // imagesPerOrder
      new Threshold(3, 5), // videosPerItem
      new Threshold(8, 10), // videosPerObject
      new Threshold(40, 50), // videosPerOrder
      new Threshold(120, 300), // secondsPerVideo
      new Threshold(2400, 3600), // secondsPerOrder
      new Threshold(2, 3), // referencesPerItem
      new Threshold(2, 3), // referencesPerPoint
      new Threshold(5, 10), // annotationsPerImage
      2097152, // draftBytes
      10485760, // referenceBytes
      104857600, // totalReferenceBytes
      30, // referencesPerOrder
      5, // referencesPerObject
      3, // referencesPerRequest
      20, // objectsPerOrder
      5, // servicesPerObject
      50, // applicationsPerOrder
      3, // customServicesPerObject
      10); // customRequestsPerOrder

  public enum Step { OBJECTS, READY, SERVICES, SERVICES_READY, CHECKLISTS, CHECKLISTS_READY }
  public enum Selection { DEFAULT, SELECTED, DESELECTED }
  public enum Intent { DEFAULT, CUSTOMER_SET, CUSTOMER_CLEARED, ADVICE_REQUESTED }
  public enum Role { REFERENCE, PRIORITY, REQUIRED }
  public enum Severity { BLOCKING, CONFIRMATION, ADVICE, INFO }
  public enum Issue { INVALID_SOURCE, LIMIT_EXCEEDED, INCOMPATIBLE_EVIDENCE, INVALID_POI,
    REQUIRED_ITEM, STALE_CONFIG, STALE_DRAFT, NEEDS_REVIEW }

  public record Problem(@NotNull Step step, UUID objectId, UUID applicationId, UUID itemKey,
      @NotBlank String field, @NotNull Issue code, @NotNull Severity severity) {}

  public record Source(@NotNull UUID applicationId, @NotNull Selection selectionIntent) {}
  public record Count(@NotNull Intent intent, @PositiveOrZero Integer value) {
    @AssertTrue
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isConsistent() {
      return (intent == Intent.CUSTOMER_SET) == (value != null);
    }
  }
  public record Overrides(@Valid Count imageCount, @Valid Count videoCount,
      @Valid Count durationSeconds, @Size(max = 1000) String notes) {}
  public record PointRequirement(@NotNull UUID poiId, @NotNull Role role,
      @PositiveOrZero int minimumImages) {}

  public record ChecklistItem(@NotNull UUID itemKey, @NotNull UUID objectId,
      @NotBlank String definitionId, @Positive long definitionRevision,
      @NotNull List<@Valid @NotNull Source> sources, @NotNull @Valid Overrides overrides,
      @NotNull List<@Valid @NotNull PointRequirement> poiRequirements,
      @NotNull List<@NotNull UUID> referenceIds) {}

  public record Body(@Min(3) @Max(3) int schemaVersion, @NotNull Step step,
      @Positive long catalogVersion, @NotNull @Valid OrderDraft.Area area,
      @NotNull List<@Valid @NotNull Item> objects, @NotNull Map<String,String> reasons,
      @Positive long serviceConfigVersion, @NotNull List<@Valid @NotNull Application> serviceApplications,
      @NotNull List<@Valid @NotNull CustomRequest> customServiceRequests,
      @NotNull List<@Valid @NotNull PairReason> pairReasons,
      @Positive long checklistConfigVersion, @NotNull List<@Valid @NotNull ChecklistItem> checklists) {}
}
