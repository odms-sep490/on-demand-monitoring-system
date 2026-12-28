package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview.Result;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

import static com.ondemandmonitoring.order.objectservice.ChecklistContract.LIMITS;

/** One customer original, with stable references to the scopes in this draft. */
public final class ChecklistRequests {
  private ChecklistRequests() {}

  public enum Kind { WORK, ADVICE }
  public enum Level { ORDER, OBJECT, SERVICE, CHECKLIST, EVIDENCE, POI }
  public enum Priority { NORMAL, HIGH }
  public enum Field { RESULT, MEDIA, IMAGES, VIDEOS, SECONDS, ANGLE, LOCATION, CRITERIA }

  public record Target(@NotNull Level level, UUID objectId, UUID applicationId,
                       @Size(max=20) String code, @Size(max=48) String groupKey, UUID pointId) {}

  public record Request(@NotNull UUID requestId, @NotNull Kind kind,
      @NotBlank @Size(max=150) String name, @NotBlank @Size(max=2000) String description,
      @Size(max=1000) String expectedResult, Priority priority,
      @Min(0) @Max(50) Integer images, @Min(0) @Max(5) Integer videos,
      @Min(0) @Max(300) Integer seconds, @NotNull List<@NotNull Field> adviceFields,
      @NotEmpty @Size(max=20) List<@NotNull @Valid Target> targets,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
      @Size(max=500) String location,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
      @Size(max=500) String angles,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
      @Size(max=20) String sourceCode) {
    public Request(UUID requestId,Kind kind,String name,String description,String expectedResult,Priority priority,
        Integer images,Integer videos,Integer seconds,List<Field> adviceFields,List<Target> targets,String location) {
      this(requestId,kind,name,description,expectedResult,priority,images,videos,seconds,adviceFields,targets,location,null,null);
    }
    public Request(UUID requestId,Kind kind,String name,String description,String expectedResult,Priority priority,
        Integer images,Integer videos,Integer seconds,List<Field> adviceFields,List<Target> targets) {
      this(requestId,kind,name,description,expectedResult,priority,images,videos,seconds,adviceFields,targets,null,null,null);
    }
  }

  public record Snapshot(Request original, String reviewStatus, String adviceStatus) {}

  private static void check(boolean valid) {
    if (!valid) throw new ApiException(ErrorCode.INVALID_REQUEST,
        "Kiểm tra nội dung, phạm vi và số lượng yêu cầu riêng.");
  }

  public static List<Snapshot> validate(OrderDraft.Body body, Result preview, List<Request> requests) {
    return validate(body,preview,requests,ChecklistPois.legacy(body.serviceApplications()));
  }

  public static List<Snapshot> validate(OrderDraft.Body body, Result preview, List<Request> requests,
                                        List<ChecklistPois.Poi> pois) {
    var ids = new HashSet<UUID>();
    var applications = new HashMap<UUID,ObjectServiceContract.Application>();
    body.serviceApplications().forEach(a -> applications.put(a.applicationId(), a));
    var work = new HashMap<UUID,Integer>();
    var snapshots = new ArrayList<Snapshot>();
    int count = 0;
    for (var r : requests) {
      check(ids.add(r.requestId()) && r.name().strip().length() >= 3 && r.description().strip().length() >= 5);
      check(r.adviceFields().stream().distinct().count() == r.adviceFields().size());
      check(r.seconds() == null || r.seconds() == 0 || (r.videos() != null && r.videos() > 0) || r.adviceFields().contains(Field.VIDEOS));
      var objects = new HashSet<UUID>();
      for (var t : r.targets()) {
        boolean order = t.level() == Level.ORDER;
        boolean service = !order && t.level() != Level.OBJECT;
        boolean task = t.level() == Level.CHECKLIST || t.level() == Level.EVIDENCE;
        check((t.objectId() != null) == !order && (t.applicationId() != null) == service
            && (t.code() != null) == task && (t.groupKey() != null) == (t.level() == Level.EVIDENCE)
            && (t.pointId() != null) == (t.level() == Level.POI));
        check(!order || r.targets().size() == 1);
        check(order || body.objects().stream().anyMatch(o -> o.id().equals(t.objectId())));
        check(objects.add(t.objectId()));
        if (r.kind() == Kind.WORK) {
          check(t.level() == Level.OBJECT || t.level() == Level.SERVICE);
          check(work.merge(t.objectId(), 1, Integer::sum) <= LIMITS.customPerObject().max());
          check(++count <= LIMITS.customPerOrder().max());
        }
        if (!service) continue;
        var app = applications.get(t.applicationId());
        check(app != null && app.objectId().equals(t.objectId()));
        if (t.pointId() != null)
          check(pois.stream().anyMatch(p -> p.id().equals(t.pointId()) &&
              p.links().stream().anyMatch(l -> l.applicationId().equals(t.applicationId()))));
        if (task) check(preview.tasks().stream().anyMatch(item ->
            item.objectId().equals(t.objectId()) && item.code().equals(t.code())
            && item.sources().stream().anyMatch(s -> s.applicationId().equals(t.applicationId()))
            && (t.groupKey() == null || item.evidence().groups().stream().anyMatch(g -> g.key().equals(t.groupKey())))));
      }
      snapshots.add(new Snapshot(r, r.kind() == Kind.WORK ? "PENDING" : null,
          r.kind() == Kind.ADVICE || !r.adviceFields().isEmpty() ? "REQUESTED" : null));
    }
    return List.copyOf(snapshots);
  }

  public static void limits(List<Snapshot> snapshots, Result result, Set<String> blocking, Set<String> warnings) {
    var counts = new HashMap<UUID,Integer>();
    snapshots.stream().map(Snapshot::original).filter(r -> r.kind() == Kind.WORK)
        .flatMap(r -> r.targets().stream()).forEach(t -> counts.merge(t.objectId(),1,Integer::sum));
    if (counts.isEmpty()) return;
    threshold(counts, LIMITS.customPerObject(), LIMITS.customPerOrder(), warnings);
    result.tasks().stream().filter(t -> t.sources().stream().anyMatch(ChecklistPreview.Source::selected))
        .forEach(t -> counts.merge(t.objectId(),1,Integer::sum));
    threshold(counts, LIMITS.itemsPerObject(), LIMITS.itemsPerOrder(), warnings);
    if (counts.values().stream().anyMatch(n -> n > LIMITS.itemsPerObject().max())
        || counts.values().stream().mapToInt(Integer::intValue).sum() > LIMITS.itemsPerOrder().max())
      blocking.add("TASK_LIMIT");
  }

  public static Set<ChecklistPreview.Origin> customOverrides(OrderDraft.Body body, List<Request> requests) {
    var set = new HashSet<ChecklistPreview.Origin>();
    if (requests == null) return set;
    for (var r : requests) {
      if (r.kind() != Kind.WORK || r.sourceCode() == null || r.sourceCode().isBlank()) continue;
      for (var t : r.targets()) {
        if (t.level() == Level.SERVICE && t.applicationId() != null) {
          set.add(new ChecklistPreview.Origin(t.applicationId(), r.sourceCode()));
        } else if (t.level() == Level.OBJECT && t.objectId() != null) {
          for (var app : body.serviceApplications()) {
            if (app.objectId().equals(t.objectId())) set.add(new ChecklistPreview.Origin(app.applicationId(), r.sourceCode()));
          }
        }
      }
    }
    return set;
  }

  public static void applyCoverage(OrderDraft.Body body, List<Snapshot> snapshots, List<UUID> uncovered) {
    if (snapshots == null || uncovered == null || uncovered.isEmpty()) return;
    for (var s : snapshots) {
      var r = s.original();
      if (r.kind() != Kind.WORK) continue;
      for (var t : r.targets()) {
        if (t.level() == Level.SERVICE && t.applicationId() != null) {
          uncovered.remove(t.applicationId());
        } else if (t.level() == Level.OBJECT && t.objectId() != null) {
          for (var app : body.serviceApplications()) {
            if (app.objectId().equals(t.objectId())) uncovered.remove(app.applicationId());
          }
        }
      }
    }
  }

  private static void threshold(Map<UUID,Integer> counts, ChecklistContract.Threshold object,
                                ChecklistContract.Threshold order, Set<String> warnings) {
    if (counts.values().stream().anyMatch(n -> n >= object.warning())
        || counts.values().stream().mapToInt(Integer::intValue).sum() >= order.warning())
      warnings.add("REQUEST_COUNT_WARNING");
  }
}
