package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class OrderDraftService {
  private final AuthenticatedUserResolver actor;
  private final ObjectCatalogService catalog;
  private final OrderDraftRepository drafts;
  private final DraftValidator validator;
  private final DraftReferenceRepository references;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private DraftServices services;

  public List<Summary> list() {
    return drafts.list(actor.getCurrentUserId());
  }

  public OrderDraft get(UUID id) {
    return drafts.get(actor.getCurrentUserId(), id);
  }

  @Transactional(readOnly=true)
  public void requireReadable(UUID id) {
    drafts.requireReadable(actor.getCurrentUserId(),id);
  }

  private OrderDraft serviceDraft(UUID id, Long version) {
    if (services == null) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    var saved = get(id);
    if (version != null && saved.version() != version)
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return saved;
  }

  @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public DraftServices.Options options(UUID id, Long version) {
    var saved = serviceDraft(id, version);
    return services.options(saved);
  }

  @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public com.ondemandmonitoring.order.objectservice.ObjectServiceContract.ValidationResult validateServices(
      UUID id, long version, Body candidate) {
    var saved = serviceDraft(id, version);
    var scope = saved.body();
    if (candidate == null) return services.validate(saved, scope);
    DraftValidator.schema(candidate);
    if (!candidate.v2() || candidate.catalogVersion() != scope.catalogVersion())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    // Candidates may only change service selections. Always evaluate against the owner's saved scope.
    var proposed = new Body(candidate.step(), scope.catalogVersion(),
        scope.area(), scope.objects(), scope.reasons(), 2, candidate.serviceConfigVersion(),
        candidate.serviceApplications(), candidate.customServiceRequests(), candidate.pairReasons());
    var result = services.validate(saved, proposed);
    if (result.valid()) references.checkFiles(id,proposed,catalog.selection().settings(),false);
    return result;
  }

  static String suggestedName(String mapName, String typeName, List<String> existing) {
    String base = (mapName.isBlank() ? typeName : mapName).strip();
    var used = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
    existing.forEach(name -> used.add(name.strip()));
    for (int n = 1; ; n++) {
      String suffix = n == 1 ? "" : " " + n;
      int end = Math.min(base.length(), 150 - suffix.length());
      if (end > 0 && Character.isHighSurrogate(base.charAt(end - 1))) end--;
      String candidate = base.substring(0, end).stripTrailing() + suffix;
      if (!used.contains(candidate)) return candidate;
    }
  }

  public OrderDraft select(
      UUID id,
      long version,
      OsmFeatures.Suggestion option,
      java.time.Instant fetched,
      boolean english,
      boolean clip) {
    if (clip && option.insideGeometry() == null) throw new ApiException(ErrorCode.INVALID_REQUEST);
    var previous = get(id);
    var body = previous.body();
    if (previous.version() != version) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var sources = drafts.origins(id);
    if (body.objects().stream()
        .anyMatch(
            i -> {
              var o = sources.get(i.id());
              return o != null && o.osm() && option.key().equals(o.osmKey());
            })) return previous;
    var type =
        catalog.selection().types().stream()
            .filter(t -> t.code().equals(option.typeCode()))
            .findFirst()
            .orElseThrow(() -> new ApiException(ErrorCode.CONCURRENT_UPDATE));
    var name =
        suggestedName(
            option.name(), english ? type.nameEn() : type.nameVi(),
            body.objects().stream().map(Item::name).toList());
    var item =
        new Item(
            UUID.randomUUID(),
            type.code(),
            name,
            "",
            Shape.POLYGON,
            clip ? option.insideGeometry() : option.geometry(),
            option.answers());
    var items = new ArrayList<>(body.objects());
    items.add(item);
    var next = body.withObjects(Step.OBJECTS, items, body.reasons());
    return persist(
        new Save(id, version, next),
        Map.of(
            item.id(),
            new DraftGeometry.Origin(
                type.code(), option.geometry(), null, option.key(), fetched, false)));
  }

  public OrderDraft startSession(Save request) {
    if (request.version() != 0) throw new ApiException(ErrorCode.INVALID_REQUEST);
    var created = persist(request, Map.of(), Mode.START_SESSION);
    drafts.startSession(actor.getCurrentUserId(), created.id());
    return get(created.id());
  }

  public int resumeSession(UUID id) {
    return drafts.resumeSession(actor.getCurrentUserId(), id);
  }

  public boolean session(UUID id, boolean leave) {
    return drafts.session(actor.getCurrentUserId(), id, leave);
  }

  public OrderDraft save(Save request) {
    return persist(request, Map.of());
  }

  private DraftRecovery recoveryStore() {
    if (services==null) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    services.requireWritable();
    return services.recovery();
  }

  @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public Optional<DraftRecovery.Impact> recovery(UUID id) {
    var store=recoveryStore();
    var current=get(id);
    if (!current.body().v2()) return Optional.empty();
    var point=store.point(id);
    if (point==null) return Optional.empty();
    return Optional.of(restoreImpact(store,current,point));
  }

  private DraftRecovery.Impact restoreImpact(DraftRecovery store,OrderDraft current,DraftRecovery.Point point) {
    var baseline=new OrderDraft(current.id(),point.base(),current.updatedAt(),current.expiresAt(),point.body());
    return store.impact(current,point.body(),null,point,true,services.validate(baseline,point.body()));
  }

  private void checkChange(OrderDraft current,DraftRecovery.Change request) {
    if (current.version()!=request.version()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    DraftGeometry.require((request.operation()==DraftRecovery.Operation.BULK)==(request.bulk()!=null),
        "Thiếu hoặc thừa chỉ dẫn hàng loạt.");
    if(request.bulk()!=null) {
      DraftGeometry.require(current.body().v2() && request.body()==null && request.convertId()==null,
          "Không nhận nội dung nháp từ thao tác hàng loạt.");
      return;
    }
    boolean restore=request.operation()==DraftRecovery.Operation.RESTORE;
    DraftGeometry.require(current.body().v2() && (restore
        ? request.body()==null && request.convertId()==null
        : request.body()!=null && request.body().v2()),"Thay đổi nháp không hợp lệ.");
  }

  private record Prepared(Body body,DraftRecovery.Impact impact) {}

  private Prepared prepareBulk(DraftRecovery store,OrderDraft current,DraftRecovery.Change change) {
    drafts.lockCatalog(current.body().catalogVersion());
    var limits=catalog.selection().settings();
    var proposal=services.bulk(current,change.bulk(),limits);
    var body=proposal.body();
    var validation=services.validate(current,body);
    for (var row:proposal.summary().rows()) {
      for (var issue:validation.blockingIssues()) {
        if (row.objectId().equals(issue.objectId()) && DraftServices.blocksDraft(issue.code()))
          row.blocked().add(issue.code());
      }
    }
    var impact=store.impact(current,body,null,store.point(current.id()),false,validation,
        change.bulk(),proposal.summary());
    if(impact.canApply()) references.checkFiles(current.id(),body,limits,false);
    return new Prepared(body,impact);
  }

  @Transactional(isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
  public DraftRecovery.Impact preview(UUID id,DraftRecovery.Change change) {
    var store=recoveryStore();
    var current=get(id);
    checkChange(current,change);
    if(change.bulk()!=null) return prepareBulk(store,current,change).impact();
    if (change.operation()==DraftRecovery.Operation.RESTORE)
      return recovery(id).orElseThrow(()->new ApiException(ErrorCode.CONCURRENT_UPDATE));
    var result=persist(new Save(id,change.version(),change.body(),change.convertId()),Map.of(),Mode.PREVIEW);
    return store.impact(current,result.body(),change.convertId(),store.point(id),false,
        services.validate(current,result.body()));
  }

  public OrderDraft apply(UUID id,DraftRecovery.Change change) {
    var store=recoveryStore();
    DraftGeometry.require(change.operationId()!=null && change.confirmation()!=null,"Thiếu xác nhận thay đổi.");
    store.lock(actor.getCurrentUserId(),id);
    var current=get(id);
    String fingerprint=store.fingerprint(id,change);
    if (store.replay(current,change,fingerprint)) return current;
    checkChange(current,change);
    boolean restore=change.operation()==DraftRecovery.Operation.RESTORE;
    var point=store.point(id);
    if (restore && point==null)
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE,"Điểm khôi phục đã hết hạn.");
    var batch=change.bulk()==null?null:prepareBulk(store,current,change);
    var impact=restore?restoreImpact(store,current,point)
        :batch!=null?batch.impact():preview(id,change);
    if (!impact.confirmation().equals(change.confirmation()))
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE,"Cần xem lại nội dung thay đổi.");
    if (!impact.canApply()) {
      if (impact.validation().blockingIssues().stream().anyMatch(p ->
          p.code()==com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.Issue.CONFIG_CHANGED))
        throw new ApiException(ErrorCode.CONCURRENT_UPDATE,"Cấu hình dịch vụ đã thay đổi.");
      throw new ApiException(ErrorCode.INVALID_REQUEST,"Cần xử lý các lỗi trước khi áp dụng.");
    }
    if (restore) store.prepareRestore(id,point);
    else store.capture(current,impact.operationType());
    var proposed=restore?point.body():batch==null?change.body():batch.body();
    var result=persist(new Save(id,current.version(),proposed,change.convertId()),
        Map.of(),restore?Mode.RESTORE:Mode.APPLY);
    if (restore) {
      if (store.point(id)==null) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
      store.clear(id);
    }
    store.receipt(result,change,fingerprint);
    return result;
  }

  private enum Mode { START_SESSION, SAVE, PREVIEW, APPLY, RESTORE }

  private OrderDraft persist(Save request, Map<UUID, DraftGeometry.Origin> trusted) {
    return persist(request,trusted,Mode.SAVE);
  }

  private OrderDraft persist(Save request, Map<UUID, DraftGeometry.Origin> trusted, Mode mode) {
    String owner = actor.getCurrentUserId();
    var previous = request.version() == 0 ? null : drafts.get(owner, request.id());
    if (previous != null && previous.version() != request.version())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var body = request.body();
    if (previous != null && previous.body().v2() && !body.v2())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE, "Không thể ghi đè nháp V2 bằng V1.");
    DraftValidator.schema(body);
    if (body.v2() && services == null) throw new ApiException(ErrorCode.INVALID_REQUEST);
    String json = drafts.encode(body);
    if (json.getBytes(StandardCharsets.UTF_8).length > 2 * 1024 * 1024)
      throw new ApiException(ErrorCode.INVALID_REQUEST, "Bản nháp vượt 2 MB.");
    drafts.lockCatalog(body.catalogVersion());

    var origins =
        previous == null ? Map.<UUID, DraftGeometry.Origin>of() : drafts.origins(request.id());
    if (request.convertId() != null) {
      var origin = origins.get(request.convertId());
      DraftGeometry.require(
          origin != null
              && origin.osm()
              && body.objects().stream().anyMatch(o -> o.id().equals(request.convertId())),
          "Nguồn không hợp lệ.");
      if (mode==Mode.PREVIEW) {
        origins.put(request.convertId(),new DraftGeometry.Origin(origin.typeCode(),origin.geometry(),
            origin.splitFrom(),origin.osmKey(),origin.fetchedAt(),true));
      } else {
        drafts.convert(request.id(), request.convertId());
        origins = drafts.origins(request.id());
      }
    }
    var sources = new HashMap<>(origins);
    sources.putAll(trusted);
    for (var item : body.objects())
      if (!origins.containsKey(item.id()) && item.splitFrom() != null) {
        var parent = origins.get(item.splitFrom());
        if (parent != null && parent.osm())
          sources.put(
              item.id(),
              new DraftGeometry.Origin(
                  item.typeCode(),
                  item.geometry(),
                  item.splitFrom(),
                  parent.osmKey(),
                  parent.fetchedAt(),
                  false));
      }
    var selection = catalog.selection();
    validator.validate(body, selection, sources);
    if (mode==Mode.SAVE && previous!=null && previous.body().v2()
        && DraftRecovery.risk(previous.body(),body,request.convertId())!=null)
      throw new ApiException(ErrorCode.INVALID_REQUEST,"DRAFT_PREVIEW_REQUIRED");
    var baseline=mode==Mode.RESTORE
        ?new OrderDraft(previous.id(),previous.version(),previous.updatedAt(),previous.expiresAt(),body):previous;
    if (body.v2() && mode!=Mode.PREVIEW) services.checkWrite(body, baseline);
    DraftGeometry.lineage(baseline == null ? null : baseline.body(), body, origins);
    var report = DraftGeometry.inspect(body, catalog.catalog(), origins, null, null, 0);
    var valid = new HashMap<String, String>();
    for (var pair : report.pairs()) {
      if (body.step() != Step.OBJECTS)
        DraftGeometry.require(
            !pair.decision().equals("DENY"), "Có đối tượng trùng hoặc quan hệ bị cấm.");
      if (pair.decision().equals("CONFIRM")) {
        var reason = body.reasons().get(pair.signature());
        if (reason != null && !reason.isBlank()) valid.put(pair.signature(), reason.trim());
        else
          DraftGeometry.require(
              body.step() == Step.OBJECTS, "Cần xác nhận và giải thích phần chồng lấn.");
      }
    }
    if (body.step() != Step.OBJECTS)
      DraftGeometry.require(
          report.zones().stream().allMatch(z -> z.status().equals("INSIDE")),
          "Hãy xử lý các đối tượng vượt biên.");
    json = drafts.encode(body.withObjects(body.step(), body.objects(), valid));
    if (mode==Mode.PREVIEW) {
      references.checkFiles(request.id(),body,selection.settings(),false);
      return new OrderDraft(request.id(),request.version(),previous.updatedAt(),previous.expiresAt(),
          body.withObjects(body.step(),body.objects(),valid));
    }
    int schema = body.v2() ? 2 : 1;
    if (request.version() == 0) drafts.insert(owner, request.id(), json, schema, mode == Mode.START_SESSION);
    else drafts.change(owner, request.id(), request.version(), json, schema);
    references.sync(request.id(), body, selection.settings());
    for (var item : body.objects())
      if (item.geometry() != null && !origins.containsKey(item.id()))
        drafts.remember(request.id(), item, sources.get(item.id()));
    return drafts.get(owner, request.id());
  }

  public DraftGeometry.Report inspect(
      UUID id, long version, UUID splitId, String axis, int percent) {
    var draft = get(id);
    if (draft.version() != version) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    drafts.lockCatalog(draft.body().catalogVersion());
    return DraftGeometry.inspect(
        draft.body(), catalog.catalog(), drafts.origins(id), splitId, axis, percent);
  }

  public void discard(UUID id, long version) {
    if (services != null && get(id).body().v2()) {
      var store=recoveryStore();
      store.lock(actor.getCurrentUserId(),id);
      store.clear(id);
    }
    drafts.change(actor.getCurrentUserId(), id, version, null, 0);
  }
}
