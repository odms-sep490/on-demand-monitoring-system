package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.Issue;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

public final class ObjectServiceContract {
  private ObjectServiceContract() {}

  public enum Step { OBJECTS, READY, SERVICES, SERVICES_READY }
  public enum Source { CATALOG, CUSTOM }
  public enum Model { SINGLE_SERVICE, OBJECT_SERVICES }

  public record DraftV2(UUID id, long version, int schemaVersion, Step step, OrderDraft.Area area,
      List<OrderDraft.Item> objects, Map<String, String> reasons, long catalogVersion,
      long serviceConfigVersion, List<Application> serviceApplications,
      List<CustomRequest> customServiceRequests, List<PairReason> pairReasons) {
    public DraftV2 {
      if (schemaVersion != 2) throw new IllegalArgumentException("Expected draft schema 2");
    }
  }

  public record CustomRequest(@NotNull UUID requestId, @Size(max=150) String name,
      @Size(max=2000) String description, @Size(max=500) String purpose,
      @Size(max=1000) String expectedResult, @NotNull @Size(max=3) List<@NotNull UUID> referenceIds,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      UUID sourceRequestId) {
    public CustomRequest(UUID id,String name,String description,String purpose,String result,List<UUID> files) {
      this(id,name,description,purpose,result,files,null);
    }
  }
  public record FocusPoint(@NotNull UUID id, double longitude, double latitude,
      @Size(max=500) String description, @PositiveOrZero int position) {}
  public record Application(@NotNull UUID applicationId, @NotNull UUID objectId, Source sourceType, UUID serviceId,
      UUID customRequestId, @Size(max=500) String reason, @Size(max=500) String purpose,
      @Size(max=500) String focusArea, @Size(max=1000) String expectedResult,
      @Size(max=1000) String notes, @NotNull @Size(max=20) List<@NotNull UUID> outputIds,
      boolean checklistAdvice, boolean outputAdvice,
      @NotNull @Size(max=5) List<@Valid @NotNull FocusPoint> focusPoints,
      @NotNull @Size(max=5) List<@NotNull UUID> referenceIds) {
    public Application {
      if (sourceType == null || (sourceType == Source.CATALOG) != (serviceId != null)
          || (sourceType == Source.CUSTOM) != (customRequestId != null))
        throw new IllegalArgumentException(Issue.INVALID_SOURCE.name());
    }
  }
  public record PairReason(@NotNull UUID objectId, UUID a, UUID b, @NotNull @Size(max=500) String reason) {
    public PairReason {
      if (a == null || b == null) throw new IllegalArgumentException("Missing application");
      var pair = new ObjectServicePolicy.Pair(a, b);
      a = pair.a();
      b = pair.b();
    }
  }
  public record Problem(Step step, UUID objectId, UUID applicationId, String field, Issue code) {}
  public record ValidationResult(boolean valid, int objectCount, int completedObjectCount,
      int serviceApplicationCount, int customRequestCount, List<Problem> blockingIssues,
      List<Problem> warnings, int managerReviewCount) {}
  public record OrderServiceSummary(Model serviceModel, int objectCount, int distinctCatalogServiceCount,
      int serviceApplicationCount, int customRequestCount, List<String> serviceNames,
      Integer managerReviewCount) {}
}
