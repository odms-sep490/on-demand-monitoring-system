package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.OrderDraft.Body;
import com.ondemandmonitoring.order.objectservice.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.ValidationResult;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;


@org.springframework.stereotype.Service
@RequiredArgsConstructor
@ConditionalOnProperty(name="odms.object-services.read-enabled", havingValue="true")
public class DraftServices {
  private final JdbcTemplate db;
  private final OrderDraftRepository drafts;

  DraftRecovery recovery() {
    return new DraftRecovery(db,drafts);
  }

  BulkSelection.Proposal bulk(OrderDraft current,BulkSelection command,
      com.ondemandmonitoring.order.catalog.ObjectCatalog.Limits limits) {
    var model=repository.load();
    if(current.body().serviceConfigVersion()!=model.settings().version())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return command.plan(current,model,limits);
  }
  private final ObjectServiceRepository repository;
  @org.springframework.beans.factory.annotation.Autowired(required=false)
  private com.ondemandmonitoring.service.repository.ServiceRepository servicesRepository;
  @org.springframework.beans.factory.annotation.Autowired(required=false)
  private com.ondemandmonitoring.service.service.IServiceImageService images;
  @Value("${odms.object-services.draft-enabled:false}")
  private boolean writable;
  @org.springframework.beans.factory.annotation.Autowired(required=false)
  private ChecklistPreview checklistPreview;

  public record Output(String id, String name, String format) {}
  public record Checklist(String content, boolean required) {}
  public record Service(UUID id, String code, String nameVi, String nameEn,
      String descriptionVi, String descriptionEn, String imageUrl, List<Output> outputs, List<Checklist> checklists,
      Map<UUID,List<ChecklistPreview.Description>> checksByObject) {}
  public record Choice(UUID serviceId, Compatibility compatibility, boolean configured,
      int displayOrder, String guidanceVi, String guidanceEn) {}
  public record ExceptionRule(UUID a, UUID b, Action action, String messageVi, String messageEn) {}
  public record Options(long draftVersion, long catalogVersion, long serviceConfigVersion,
      boolean writable, Limits limits, boolean allowCustom, boolean allowBulk,
      boolean checklistAdvice, boolean outputAdvice, boolean allowPhotos,
      List<Service> services, Map<String,List<Choice>> byType, List<ExceptionRule> rules,
      ValidationResult validation, List<Output> customOutputs) {}

  Catalog validatedCatalog(Body body, OrderDraft baseline) {
    return validatedCatalog(body,baseline,null);
  }

  Catalog validatedCatalog(Body body, OrderDraft baseline, String order) {
    DraftValidator.schema(body);
    var catalog=repository.load();
    // Only an already submitted scope may carry multiple services through a revision.
    // Never trust a client-supplied baseline or an unsubmitted recovery point as proof.
    var retained = new HashSet<ServiceDraftValidation.FrozenSelection>();
    if (body.v2() && body.serviceApplications().stream().map(Application::objectId).distinct().count()
        < body.serviceApplications().size()) {
      retained.addAll(db.query("""
          select s.object_id,s.application_id,s.service_id,s.custom_request_id
          from order_object_services s
          join order_scope_heads h on h.order_id=s.order_id and h.current_id=s.revision_id
          where h.order_id=? or exists (
            select 1 from order_drafts d where d.id=? and d.order_id=h.order_id
              and d.base_scope_revision_id=h.current_id)
          """,(r,i)->new ServiceDraftValidation.FrozenSelection(r.getObject(1,UUID.class),
              r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class)),
          order,baseline==null ? null : baseline.id()));
    }
    DraftGeometry.require(evaluate(body,baseline,catalog,retained).valid(),"Phạm vi dịch vụ không hợp lệ.");
    return catalog;
  }

  List<Output> customOutputs() {
    return db.query("""
        select id,name,default_format from deliverable_types
        where is_active and btrim(name)<>'' order by name,id
        """,(r,i)->new Output(r.getString(1),r.getString(2),r.getString(3)));
  }

  private ValidationResult evaluate(Body body, OrderDraft previous, Catalog catalog) {
    return evaluate(body,previous,catalog,Set.of());
  }

  private ValidationResult evaluate(Body body, OrderDraft previous, Catalog catalog,
      Set<ServiceDraftValidation.FrozenSelection> retained) {
    Map<UUID,Set<String>> supported = new HashMap<>();
    Set<UUID> outside = new HashSet<>();
    if (body.v2() && body.serviceApplications().stream().anyMatch(a -> !a.outputIds().isEmpty())) {
      db.query("""
          select p.id,t.id from object_service_profiles p
          join service_deliverables d on d.service_id=p.catalog_service_id
          join deliverable_types t on t.id=d.deliverable_type_id
          where p.active and t.is_active and btrim(t.name)<>''
          """,r -> {
        supported.computeIfAbsent(r.getObject(1,UUID.class),k->new HashSet<>()).add(r.getString(2));
      });
      supported.put(null,new HashSet<>(customOutputs().stream().map(Output::id).toList()));
    }
    if (body.v2() && body.serviceApplications().stream().anyMatch(a -> !a.focusPoints().isEmpty())) {
      outside.addAll(db.queryForList("""
          with draft as (select ?::jsonb doc),
          shapes as materialized (
            select obj->>'id' id, ST_SetSRID(ST_GeomFromGeoJSON(
              case when obj->>'typeCode'='WHOLE_AREA' then doc->'area'->'coverageArea'
                   else obj->'geometry' end),4326) geom
            from draft, jsonb_array_elements(doc->'objects') obj)
          select (pt->>'id')::uuid
          from draft, jsonb_array_elements(doc->'serviceApplications') app,
            jsonb_array_elements(app->'focusPoints') pt, shapes s
          where s.id=app->>'objectId' and not ST_Covers(s.geom,ST_SetSRID(
            ST_MakePoint((pt->>'longitude')::float8,(pt->>'latitude')::float8),4326))
          """,UUID.class,drafts.encode(body)));
    }
    return ServiceDraftValidation.evaluate(body,previous,catalog,supported,outside,retained);
  }

  void requireWritable() {
    if (!writable) throw new ApiException(ErrorCode.INVALID_REQUEST, "Nháp dịch vụ chỉ cho phép đọc.");
  }

  void checkWrite(Body body, OrderDraft previous) {
    requireWritable();
    if (db.queryForList("""
        SELECT version FROM order_service_settings WHERE singleton AND version=? FOR SHARE
        """,Long.class,body.serviceConfigVersion()).isEmpty())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE, "Cấu hình dịch vụ đã thay đổi.");
    var catalog = repository.load();
    if (!catalog.settings().allowBulk() && previous!=null && previous.body().v2()) {
      var changed=new HashSet<>(body.serviceApplications());
      for(var app:previous.body().serviceApplications()) if(!changed.remove(app)) changed.add(app);
      if(ScopeAllocation.removed(previous.body(),body)) {
        // Count edits on surviving objects only. ScopeAllocation checks each new target.
        var surviving=new HashSet<UUID>();
        previous.body().objects().forEach(i->surviving.add(i.id()));
        surviving.retainAll(body.objects().stream().map(OrderDraft.Item::id).toList());
        changed.removeIf(a->!surviving.contains(a.objectId()));
      }
      if(changed.stream().map(a->a.objectId()).distinct().count()>1)
        throw new ApiException(ErrorCode.INVALID_REQUEST,"Chưa cho phép thao tác hàng loạt.");
    }
    var validation = evaluate(body, previous, catalog);
    blocking(body,validation,previous==null?null:previous.body()).ifPresent(issue -> {
      throw new ApiException(ErrorCode.INVALID_REQUEST,issue.name());
    });
  }

  static boolean blocksDraft(Issue issue) {
    return !Set.of(Issue.SERVICE_REQUIRED,Issue.REASON_REQUIRED,Issue.OUTPUT_REQUIRED,
        Issue.POINT_MOVED).contains(issue);
  }

  static Optional<Issue> blocking(Body body,ValidationResult validation,Body previous) {
    // An existing selection can become unavailable after a scope or catalog change.
    // Keep it editable, but never accept a new invalid choice or mark the draft ready.
    var retained=new HashMap<UUID,Application>();
    if(previous!=null && previous.v2()) previous.serviceApplications().forEach(a->retained.put(a.applicationId(),a));
    for(var problem:validation.blockingIssues()) {
      var issue=problem.code();
      if(body.step()==OrderDraft.Step.SERVICES_READY) return Optional.of(issue);
      if(!blocksDraft(issue)) continue;
      var prior=retained.get(problem.applicationId());
      if(prior!=null && (issue==Issue.UNSUPPORTED || issue==Issue.SERVICE_INACTIVE || issue==Issue.INVALID_OUTPUT)
          && body.serviceApplications().stream().anyMatch(a->a.applicationId().equals(prior.applicationId())
              && ScopeAllocation.sameSelection(prior,a)
              && (issue!=Issue.INVALID_OUTPUT || (prior.outputIds().containsAll(a.outputIds())
                  && new HashSet<>(a.outputIds()).size()==a.outputIds().size())))) continue;
      return Optional.of(issue);
    }
    return Optional.empty();
  }

  ValidationResult validate(OrderDraft saved, Body body) {
    DraftValidator.schema(body);
    return evaluate(body, saved, repository.load());
  }

  Options options(OrderDraft draft) {
    var model = repository.load();
    var s = model.settings();
    long catalogVersion = db.queryForObject(
        "SELECT version FROM monitoring_object_settings WHERE singleton", Long.class);
    Set<UUID> visible = new HashSet<>();
    Map<String,List<Choice>> byType = new LinkedHashMap<>();
    for (var item : draft.body().objects()) {
      byType.computeIfAbsent(item.typeCode(), type -> model.options(type).stream()
          .filter(o -> o.profile().selectable() && o.compatibility()!=Compatibility.NOT_SUPPORTED)
          .map(o -> {
            UUID id = o.profile().id();
            visible.add(id);
            var link = model.matrix().getOrDefault(type,Map.of()).get(id);
            return new Choice(id,o.compatibility(),o.configured(),o.displayOrder(),
                link==null?"":link.guidanceVi(),link==null?"":link.guidanceEn());
          }).toList());
    }
    Map<UUID,List<Output>> outputs = new HashMap<>();
    Map<UUID,List<Checklist>> checks = new HashMap<>();
    if (!visible.isEmpty()) {
      db.query("""
          SELECT p.id,t.id,t.name,t.default_format FROM object_service_profiles p
          JOIN service_deliverables d ON d.service_id=p.catalog_service_id
          JOIN deliverable_types t ON t.id=d.deliverable_type_id
          WHERE p.active AND t.is_active AND btrim(t.name)<>'' ORDER BY p.id,t.name,t.id
          """, r -> {
        outputs.computeIfAbsent(r.getObject(1,UUID.class),k->new ArrayList<>())
            .add(new Output(r.getString(2),r.getString(3),r.getString(4)));
      });
      if (checklistPreview==null) db.query("""
          SELECT p.id,c.content,l.is_required FROM object_service_profiles p
          JOIN service_checklists l ON l.service_id=p.catalog_service_id
          JOIN checklist_definitions c ON c.id=l.checklist_id
          WHERE p.active AND c.is_active AND btrim(c.content)<>'' ORDER BY p.id,l.display_order,c.id
          """, r -> {
        checks.computeIfAbsent(r.getObject(1,UUID.class),k->new ArrayList<>())
            .add(new Checklist(r.getString(2),r.getBoolean(3)));
      });
    }
    var profiles = model.profiles().stream().filter(p -> visible.contains(p.id())).toList();
    Map<String,String> urls = new HashMap<>();
    if (!profiles.isEmpty() && servicesRepository!=null && images!=null) {
      var ids = profiles.stream().map(Profile::catalogServiceId).toList();
      for (var service : servicesRepository.findAllById(ids)) {
        try {
          urls.put(service.getId(),images.getImageUrl(service));
        } catch (RuntimeException unavailable) {
          // An unavailable image must not prevent selecting a service.
          urls.put(service.getId(),service.getImageUrl());
        }
      }
    }
    Map<String,List<UUID>> visibleByType=new HashMap<>();
    byType.forEach((type,rows)->visibleByType.put(type,rows.stream().map(Choice::serviceId).toList()));
    var descriptions=checklistPreview==null ? null :
        checklistPreview.descriptions(draft.body().objects(),visibleByType);
    var services = profiles.stream()
        .map(p -> new Service(p.id(),p.code(),p.nameVi(),p.nameEn(),p.descriptionVi(),p.descriptionEn(),
            urls.get(p.catalogServiceId()),
            outputs.getOrDefault(p.id(),List.of()),checks.getOrDefault(p.id(),List.of()),
            descriptions==null ? null : descriptions.getOrDefault(p.id(),Map.of()))).toList();
    List<ExceptionRule> rules = new ArrayList<>();
    model.rules().forEach((pair,rule) -> {
      if (rule.active() && visible.contains(pair.a()) && visible.contains(pair.b()))
        rules.add(new ExceptionRule(pair.a(),pair.b(),rule.action(),rule.messageVi(),rule.messageEn()));
    });
    return new Options(draft.version(),catalogVersion,s.version(),writable,s.limits().forCustomerDraft(),s.allowCustom(),
        s.allowBulk(),s.checklistAdvice(),s.outputAdvice(),s.allowPhotos(),services,byType,rules,
        evaluate(draft.body(), draft, model),customOutputs());
  }
}
