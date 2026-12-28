package com.ondemandmonitoring.order.draft;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.objectservice.*;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Request;
import com.ondemandmonitoring.order.objectservice.ChecklistPois.Poi;
import com.ondemandmonitoring.order.draft.ChecklistPhotos.Photo;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name={"odms.objects.wizard-enabled","odms.object-services.read-enabled",
    "odms.object-services.draft-enabled","odms.object-checklists.enabled",
    "odms.object-checklists.draft-enabled"},havingValue="true")
public class ChecklistDraftService {
  private final JdbcTemplate db;
  private final AuthenticatedUserResolver actor;
  private final DraftServices services;
  private final ChecklistPreview engine;
  private final MonitoringAreaService areas;
  private final DraftReferenceRepository references;
  private final ObjectCatalogService objectCatalog;
  private final IMediaObjectStorage storage;
  private static final ObjectMapper JSON=new ObjectMapper();

  public record Command(@Positive long version,@NotNull UUID operationId,
      @NotNull @Size(max=500) List<@NotNull @Valid Choice> choices,
      @Size(max=64) String confirmation,boolean ready,boolean acceptWarnings,
      @Size(max=60) List<@NotNull @Valid Request> requests,
      @Size(max=250) List<@NotNull @Valid Poi> pois,
      @Size(max=30) List<@NotNull @Valid Photo> photos,@Valid Action action,
      @Size(max=50) Map<@NotNull UUID, @NotNull @Size(max=60) List<@NotBlank @Size(max=48) String>> checklistOrder) {
    public Command(long version,UUID operationId,List<Choice> choices,String confirmation,
                   boolean ready,boolean acceptWarnings,List<Request> requests,List<Poi> pois,List<Photo> photos,Action action) {
      this(version,operationId,choices,confirmation,ready,acceptWarnings,requests,pois,photos,action,null);
    }
    public Command(long version,UUID operationId,List<Choice> choices,String confirmation,
                   boolean ready,boolean acceptWarnings,List<Request> requests,List<Poi> pois,List<Photo> photos) {
      this(version,operationId,choices,confirmation,ready,acceptWarnings,requests,pois,photos,null);
    }
    public Command(long version,UUID operationId,List<Choice> choices,String confirmation,
                   boolean ready,boolean acceptWarnings,List<Request> requests,List<Poi> pois) {
      this(version,operationId,choices,confirmation,ready,acceptWarnings,requests,pois,null);
    }
    public Command(long version,UUID operationId,List<Choice> choices,String confirmation,
                   boolean ready,boolean acceptWarnings,List<Request> requests) {
      this(version,operationId,choices,confirmation,ready,acceptWarnings,requests,null);
    }
    public Command(long version,UUID operationId,List<Choice> choices,String confirmation,
                   boolean ready,boolean acceptWarnings) {
      this(version,operationId,choices,confirmation,ready,acceptWarnings,null);
    }
    public Command(long version,UUID operationId,List<Choice> choices,String confirmation) {
      this(version,operationId,choices,confirmation,false,false);
    }
  }
  @org.springframework.beans.factory.annotation.Value("${odms.object-checklists.bulk-enabled:false}")
  private boolean bulkEnabled;

  public enum Mode { REFRESH, RESTORE, RESET, SCOPE, BULK }
  public record Filter(@NotNull @Size(max=100) List<@NotNull UUID> paused,
                       @Size(min=3,max=100) List<@NotNull @Size(min=2,max=2) List<@NotNull Double>> boundary) {}
  public enum Part { ALL, CHOICES, REQUESTS, POIS, PHOTOS }
  public record Action(@NotNull Mode mode,@NotNull Part part,UUID pointId,UUID objectId,UUID applicationId,
                       @Size(max=20) String code,boolean defaults,@Valid Filter filter,@Valid ChecklistBulk.Spec bulk) {
    public Action(Mode mode,Part part,UUID pointId,UUID objectId,UUID applicationId,String code,boolean defaults,Filter filter) {
      this(mode,part,pointId,objectId,applicationId,code,defaults,filter,null);
    }
    public Action(Mode mode,Part part,UUID pointId,UUID objectId,UUID applicationId,String code,boolean defaults) {
      this(mode,part,pointId,objectId,applicationId,code,defaults,null);
    }
    boolean includes(Part section) { return part==Part.ALL || part==section; }
    UUID photoPoint() { return includes(Part.PHOTOS) ? pointId : null; }
  }
  public record Point(UUID id,long version,long resultVersion,String operation,boolean compact,
                      long expiresAt,long undoMillis) {}
  public record View(UUID id,long version,Map<?,?> body,String confirmation,int requestSchema,int poiSchema,int photoSchema,int recoverySchema,
                     List<ChecklistBulk.Line> bulkResults) {}
  private record Row(UUID id,long version,int schema,ObjectNode body) {
    View view(String token) { return new View(id,version,JSON.convertValue(body,Map.class),token,1,1,1,1,List.of()); }
  }

  private static ApiException stale() { return new ApiException(ErrorCode.CONCURRENT_UPDATE); }
  private static String digest(Object value) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
    } catch (Exception ex) { throw new IllegalStateException(ex); }
  }

  private Row load(String user,UUID id,boolean lock) {
    return db.query("""
        SELECT version,schema_version,body FROM order_drafts
        WHERE user_id=? AND id=? AND status='ACTIVE' AND expires_at>clock_timestamp() AND schema_version IN (2,3)
        """+(lock?" FOR UPDATE":""),(r,i)->{
      try { return new Row(id,r.getLong(1),r.getInt(2),(ObjectNode)JSON.readTree(r.getString(3))); }
      catch(com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(ex); }
    },user,id).stream().findFirst().orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  @Transactional(readOnly=true)
  public View read(UUID id) {
    var row=load(actor.getCurrentUserId(),id,false);
    if(row.schema()!=3) throw stale();
    return row.view(null);
  }

  @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
  public View preview(UUID id,Command command) {
    var user=actor.getCurrentUserId();
    return build(user,load(user,id,false),command,false);
  }

  @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
  public List<Point> history(UUID id) {
    var row=load(actor.getCurrentUserId(),id,false);
    if(row.schema()!=3) throw stale();
    return db.query("""
        SELECT point_id,base_version,result_version,operation_type,compact,expires_at,
          greatest(0,extract(epoch from created_at+interval '15 seconds'-clock_timestamp())*1000)
        FROM order_draft_recovery_points WHERE draft_id=? AND schema_version=3 AND expires_at>clock_timestamp()
        ORDER BY result_version DESC
        """,(r,i)->new Point(r.getObject(1,UUID.class),r.getLong(2),r.getLong(3),r.getString(4),
            r.getBoolean(5),r.getTimestamp(6).getTime(),r.getLong(7)),id);
  }

  private static List<Choice> choices(JsonNode node) {
    return node==null ? List.of() : Arrays.asList(JSON.convertValue(node,Choice[].class));
  }

  // Rebuild derived requirements from server-owned inputs. Never replace the area or service scope.
  private Command materialize(Row row,Command c,boolean lock) {
    var a=c.action();
    if(a==null) return c;
    if(row.schema()!=3 || !c.choices().isEmpty() || c.ready() || c.photos()!=null || c.pois()!=null || c.requests()!=null
        || (a.mode()==Mode.RESTORE)!=(a.pointId()!=null)
        || a.defaults() && a.mode()!=Mode.REFRESH
        || (a.mode()==Mode.SCOPE)!=(a.filter()!=null)
        || (a.mode()==Mode.BULK)!=(a.bulk()!=null)
        || a.mode()==Mode.BULK && (!bulkEnabled || a.part()!=Part.CHOICES || a.objectId()!=null
            || a.applicationId()!=null || a.code()!=null || c.acceptWarnings())
        || a.mode()==Mode.SCOPE && a.part()!=Part.ALL
        || a.mode()==Mode.REFRESH && a.part()!=Part.ALL
        || a.mode()==Mode.RESET && a.part()!=Part.CHOICES
        || a.part()!=Part.CHOICES && (a.objectId()!=null || a.applicationId()!=null || a.code()!=null))
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    if(a.mode()==Mode.BULK) return c;
    ObjectNode source=row.body();
    if(a.pointId()!=null) source=db.query("""
        SELECT body FROM order_draft_recovery_points
        WHERE draft_id=? AND point_id=? AND schema_version=3 AND expires_at>clock_timestamp()
        """+(lock?" FOR SHARE":""),(r,i)->{
          try { return (ObjectNode)JSON.readTree(r.getString(1)); }
          catch(com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(ex); }
        },row.id(),a.pointId()).stream().findFirst().orElseThrow(ChecklistDraftService::stale);
    Set<UUID> apps=new HashSet<>();
    for(var app:row.body().path("serviceApplications")) {
      UUID id=UUID.fromString(app.path("applicationId").asText());
      if((a.applicationId()==null || a.applicationId().equals(id))
          && (a.objectId()==null || a.objectId().toString().equals(app.path("objectId").asText()))) apps.add(id);
    }
    if(apps.isEmpty() && (a.objectId()!=null || a.applicationId()!=null)) throw stale();
    java.util.function.Predicate<Choice> matches=x->a.includes(Part.CHOICES) && apps.contains(x.applicationId())
        && (a.code()==null || a.code().equals(x.code()));
    var next=new ArrayList<>(choices(row.body().get("choices")));
    next.removeIf(matches);
    if(a.mode()!=Mode.RESET && !a.defaults()) choices(source.get("choices")).stream().filter(matches).forEach(next::add);
    boolean restore=a.mode()==Mode.RESTORE;
    return new Command(c.version(),c.operationId(),next,c.confirmation(),false,false,
        restore && a.includes(Part.REQUESTS) ? source.path("checklistRequests").findValues("original").stream()
            .map(x->JSON.convertValue(x,Request.class)).toList() : null,
        restore && a.includes(Part.POIS) ? Arrays.asList(JSON.convertValue(source.path("pois"),Poi[].class)) : null,
        restore && a.includes(Part.PHOTOS) ? Arrays.asList(JSON.convertValue(source.path("checklistPhotos"),Photo[].class)) : null,a);
  }

  // A temporary checklist boundary can only narrow the validated order area.
  // Keep original inputs intact so re-enabling a source reuses its identity and links.
  private Set<UUID> suspended(OrderDraft.Body body,Filter filter) {
    var paused=new TreeSet<UUID>();
    if(filter==null) return paused;
    paused.addAll(filter.paused());
    if(paused.size()!=filter.paused().size() || !body.serviceApplications().stream()
        .map(a->a.applicationId()).toList().containsAll(paused)) throw new ApiException(ErrorCode.INVALID_REQUEST);
    if(filter.boundary()!=null) {
      var ring=new ArrayList<>(filter.boundary());
      ring.add(ring.getFirst());
      var zone=MonitoringAreaService.parse(Map.of("type","Polygon","coordinates",List.of(ring)));
      var area=MonitoringAreaService.parse(body.area().coverageArea());
      if(!area.covers(zone)) throw new ApiException(ErrorCode.INVALID_REQUEST);
      var outside=new HashSet<UUID>();
      for(var item:body.objects()) {
        var geometry=item.geometry()==null?area:DraftGeometry.parse(item.geometry());
        if(!zone.covers(geometry)) outside.add(item.id());
      }
      for(var app:body.serviceApplications()) if(outside.contains(app.objectId())) paused.add(app.applicationId());
    }
    return paused;
  }

  private View build(String user,Row row,Command command,boolean lock) {
    if (command.version()!=row.version()) throw stale();
    command=materialize(row,command,lock);
    var action=command.action();
    boolean refresh=action!=null && action.mode()==Mode.REFRESH;
    ObjectNode scope=row.body().deepCopy();
    var filter=JSON.convertValue(scope.remove("checklistFilter"),Filter.class);
    scope.remove("suspendedApplications");
    if(action!=null && action.mode()==Mode.SCOPE) filter=action.filter();
    if(action!=null && action.mode()==Mode.RESTORE && action.part()==Part.ALL)
      filter=db.queryForObject("select body->'checklistFilter' from order_draft_recovery_points where draft_id=? and point_id=?",
          (r,i)->{
            try { return r.getString(1)==null?null:JSON.readValue(r.getString(1),Filter.class); }
            catch(com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException(ex); }
          },row.id(),action.pointId());
    var previous=scope.remove("checklistRequests");
    var storedPois=scope.remove("pois");
    var oldPhotos=scope.remove("checklistPhotos");
    var storedOrder=scope.remove("checklistOrder");
    scope.remove("photoFileIds");
    scope.remove("poiCoverage");
    if(row.schema()==3) {
      scope.remove(List.of("choices","preview","baseline","checklists","checklistConfigVersion","serviceNames"));
      scope.put("schemaVersion",2).put("step","SERVICES_READY");
    }
    var version=db.queryForObject("SELECT version FROM monitoring_object_settings WHERE singleton",Long.class);
    Long serviceVersion=db.queryForObject("SELECT version FROM order_service_settings WHERE singleton",Long.class);
    if(refresh) scope.put("catalogVersion",version).put("serviceConfigVersion",serviceVersion);
    var body=JSON.convertValue(scope,OrderDraft.Body.class);
    if(!Objects.equals(body.serviceConfigVersion(),serviceVersion)) throw stale();
    if(body.step()!=OrderDraft.Step.SERVICES_READY) throw new ApiException(ErrorCode.INVALID_REQUEST);
    var saved=new OrderDraft(row.id(),row.version(),null,null,body);
    var catalog=services.validatedCatalog(body,saved);
    var stamp=db.queryForObject("SELECT coalesce(max(id),0)+1,count(*) FROM service_checklist_object_rules WHERE state<>'DRAFT'",
        (r,i)->new long[]{r.getLong(1),r.getLong(2)});
    long rules=stamp[0];
    if(version==null || version!=body.catalogVersion() ||
        (!refresh && row.schema()==3 && row.body().path("checklistConfigVersion").asLong()!=rules)) throw stale();
    var prior=storedPois==null ? ChecklistPois.legacy(body.serviceApplications())
        : Arrays.asList(JSON.convertValue(storedPois,Poi[].class));
    var pois=command.pois()==null ? prior : command.pois();
    var suspended=suspended(body,filter);
    var published=engine.catalog(body,rules,stamp[1],lock || refresh);
    var batch=action==null || action.bulk()==null ? null :
        ChecklistBulk.plan(published,body,choices(row.body().get("choices")),pois,suspended,action.bulk());
    var choices=(batch==null?command.choices():batch.choices()).stream()
        .sorted(Comparator.comparing(Choice::applicationId).thenComparing(Choice::code)).toList();
    if(!pois.isEmpty()) areas.checkRegion(MonitoringAreaService.parse(body.area().coverageArea())).warning();
    var poiWarnings=new TreeSet<String>();
    var coverage=ChecklistPois.validate(db,body,pois,prior,poiWarnings);
    scope.set("pois",JSON.valueToTree(pois));
    scope.set("poiCoverage",JSON.valueToTree(coverage));
    var requests=command.requests();
    if(requests==null) requests=previous==null ? List.of() :
        Arrays.stream(JSON.convertValue(previous,ChecklistRequests.Snapshot[].class))
            .map(ChecklistRequests.Snapshot::original).toList();
    var customWorkOverrides=ChecklistRequests.customOverrides(body,requests);
    var result=published.load(body,choices,pois,customWorkOverrides,true);
    ChecklistPois.checkLinks(pois,result,poiWarnings);
    var names=scope.putObject("serviceNames");
    catalog.profiles().stream().filter(p->body.serviceApplications().stream().anyMatch(a->p.id().equals(a.serviceId())))
        .forEach(p->names.putObject(p.id().toString()).put("vi",p.nameVi()).put("en",p.nameEn()));
    // Older clients omit requests. Only an explicit empty list clears saved originals.
    var snapshots=ChecklistRequests.validate(body,result,requests,pois);
    if(!snapshots.isEmpty()) scope.set("checklistRequests",JSON.valueToTree(snapshots));
    var uncovered=new ArrayList<>(result.uncovered());
    ChecklistRequests.applyCoverage(body,snapshots,uncovered);
    Map<UUID,List<String>> orderMap=command.checklistOrder();
    if(orderMap==null && storedOrder!=null) {
      orderMap=JSON.convertValue(storedOrder,new com.fasterxml.jackson.core.type.TypeReference<Map<UUID,List<String>>>(){});
    }
    if(orderMap!=null && !orderMap.isEmpty()) scope.set("checklistOrder",JSON.valueToTree(orderMap));
    result=new ChecklistPreview.Result(sortTasks(result.tasks(),orderMap),List.copyOf(uncovered),result.advice());
    var complete=result;
    if(filter!=null && (!filter.paused().isEmpty() || filter.boundary()!=null)) {
      scope.set("checklistFilter",JSON.valueToTree(filter));
      scope.set("suspendedApplications",JSON.valueToTree(suspended));
    }
    if(!suspended.isEmpty()) {
      var active=new OrderDraft.Body(body.step(),body.catalogVersion(),body.area(),body.objects(),body.reasons(),
          body.schemaVersion(),body.serviceConfigVersion(),body.serviceApplications().stream()
          .filter(a->!suspended.contains(a.applicationId())).toList(),body.customServiceRequests(),body.pairReasons());
      var sub=published.load(active,choices.stream().filter(c->!suspended.contains(c.applicationId())).toList(),pois,customWorkOverrides,true);
      var subUncovered=new ArrayList<>(sub.uncovered());
      ChecklistRequests.applyCoverage(active,snapshots,subUncovered);
      result=new ChecklistPreview.Result(sortTasks(sub.tasks(),orderMap),List.copyOf(subUncovered),sub.advice());
    }
    var blocking=result.blocking();
    if(!suspended.isEmpty()) blocking.add("SUSPENDED_APPLICATIONS");
    var warnings=result.warnings();
    warnings.addAll(poiWarnings);
    var photos=command.photos()!=null ? command.photos() : oldPhotos==null ? List.<Photo>of()
        : Arrays.asList(JSON.convertValue(oldPhotos,Photo[].class));
    if(command.photos()!=null && !photos.isEmpty() && !Boolean.TRUE.equals(db.queryForObject(
        "select allow_photos from order_service_settings where singleton",Boolean.class)))
      throw new ApiException(ErrorCode.INVALID_REQUEST,"Chức năng ảnh tham khảo đang tắt.");
    var usage=ChecklistPhotos.validate(row.id(),body,pois,requests,complete,photos,warnings,references,storage,objectCatalog,
        action==null?null:action.photoPoint());
    scope.set("checklistPhotos",JSON.valueToTree(photos));
    scope.set("photoFileIds",JSON.valueToTree(usage.files()));
    ChecklistRequests.limits(snapshots,result,blocking,warnings);
    if(command.ready() && (row.schema()!=3 || !blocking.isEmpty()
        || !warnings.isEmpty() && !command.acceptWarnings()))
      throw new ApiException(ErrorCode.INVALID_REQUEST,"Cần xử lý các lỗi và xác nhận cảnh báo trước khi hoàn tất.");
    scope.put("schemaVersion",3).put("step",command.ready()?"CHECKLISTS_READY":"CHECKLISTS").put("checklistConfigVersion",rules);
    scope.set("choices",JSON.valueToTree(choices));
    ObjectNode preview=JSON.valueToTree(result);
    preview.set("blocking",JSON.valueToTree(blocking));
    preview.set("warnings",JSON.valueToTree(warnings));
    scope.set("preview",preview);
    scope.set("baseline",row.schema()==3 && !refresh?row.body().get("baseline"):JSON.valueToTree(published.baseline(body)));
    var items=scope.putArray("checklists");
    for(var task:result.tasks()) {
      var target=items.addObject();
      String key=task.objectId()+"/"+task.code()+"/"+task.sources().getFirst().applicationId();
      target.put("itemKey",UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString())
          .put("objectId",task.objectId().toString()).put("definitionId",task.code()).put("definitionRevision",task.revision());
      var sources=target.putArray("sources");
      for(var s:task.sources()) sources.addObject().put("applicationId",s.applicationId().toString())
          .put("selectionIntent",s.intent().name());
      var requirements=target.putArray("poiRequirements");
      var seen=new HashSet<UUID>();
      for(var source:task.sources()) if(source.selected()) for(var p:pois)
        for(var link:p.links()) if(link.applicationId().equals(source.applicationId())
            && (link.code()==null || link.code().equals(task.code())) && seen.add(p.id())) {
          int minimum=task.evidence().groups().stream().mapToInt(g->g.points().getOrDefault(p.id(),0)).max().orElse(0);
          requirements.addObject().put("poiId",p.id().toString()).put("role",link.role().name())
              .put("minimumImages",minimum);
        }
      target.set("referenceIds",JSON.valueToTree(usage.tasks().getOrDefault(task,Set.of())));
      var overrides=target.putObject("overrides");
      overrides.put("notes",task.sources().stream().map(Source::notes).filter(Objects::nonNull).findFirst().orElse(null));
      var edits=choices.stream().filter(c->c.code().equals(task.code()) && c.evidence()!=null
          && task.sources().stream().anyMatch(s->s.applicationId().equals(c.applicationId())))
          .flatMap(c->c.evidence().stream()).toList();
      var main=edits.stream().filter(e->e.key().equals("MAIN")).findFirst().orElse(null);
      count(overrides,"imageCount","images",main,main==null?null:main.images());
      count(overrides,"videoCount","videos",main,main==null?null:main.videos());
      count(overrides,"durationSeconds","seconds",main,main==null?null:main.seconds());
    }
    var previewView=new Row(row.id(),row.version(),3,scope).view(digest(List.of(user,row.id(),command.version(),
        command.operationId(),digest(action),choices,rules,body.catalogVersion(),body.serviceConfigVersion(),command.ready(),command.acceptWarnings(),snapshots,pois,coverage,photos,suspended,orderMap==null?Map.of():orderMap)));
    if(batch==null) return previewView;
    boolean allowed=batch.applicable() && blocking.stream().allMatch("SUSPENDED_APPLICATIONS"::equals)
        && complete.blocking().isEmpty();
    return new View(row.id(),row.version(),previewView.body(),allowed?previewView.confirmation():null,1,1,1,1,batch.lines());
  }

  private static List<Task> sortTasks(List<Task> tasks, Map<UUID,List<String>> orderMap) {
    if(orderMap==null || orderMap.isEmpty()) return tasks;
    var indexed=new ArrayList<Task>(tasks);
    var originalIndex=new HashMap<Task,Integer>();
    for(int i=0;i<tasks.size();i++) originalIndex.put(tasks.get(i),i);
    indexed.sort((a,b)->{
      int objCmp=a.objectId().compareTo(b.objectId());
      if(objCmp!=0) return Integer.compare(originalIndex.get(a),originalIndex.get(b));
      var list=orderMap.get(a.objectId());
      if(list==null || list.isEmpty()) return Integer.compare(originalIndex.get(a),originalIndex.get(b));
      int ia=list.indexOf(a.code());
      int ib=list.indexOf(b.code());
      if(ia>=0 && ib>=0) return Integer.compare(ia,ib);
      if(ia>=0) return -1;
      if(ib>=0) return 1;
      return Integer.compare(originalIndex.get(a),originalIndex.get(b));
    });
    return List.copyOf(indexed);
  }

  private static void count(ObjectNode node,String key,String name,EvidencePlan.Input main,Integer value) {
    var field=node.putObject(key);
    field.put("intent",main==null?"DEFAULT":main.intents().get(name).name());
    if(value==null) field.putNull("value"); else field.put("value",value);
  }

  record Prepared(OrderDraft.Body scope,Map<?,?> document) {}

  @Transactional(propagation=Propagation.MANDATORY)
  public Prepared prepareSnapshot(UUID id,long version,UUID key) {
    String user=actor.getCurrentUserId();
    var row=load(user,id,true);
    if(row.schema()!=3 || row.version()!=version || !"CHECKLISTS_READY".equals(row.body().path("step").asText()))
      throw stale();
    lockConfiguration();
    var command=new Command(version,key,choices(row.body().get("choices")),null,true,true);
    var rebuilt=build(user,row,command,true);
    if(!Boolean.TRUE.equals(db.queryForObject("select body=?::jsonb from order_drafts where id=?",Boolean.class,
        JSON.valueToTree(rebuilt.body()).toString(),id))) throw stale();
    var scope=row.body().deepCopy();
    scope.retain("area","objects","reasons","catalogVersion","serviceConfigVersion","serviceApplications",
        "customServiceRequests","pairReasons");
    scope.put("schemaVersion",2).put("step","SERVICES_READY");
    return new Prepared(JSON.convertValue(scope,OrderDraft.Body.class),rebuilt.body());
  }

  private void lockConfiguration() {
    db.execute("LOCK TABLE service_checklist_object_rules IN SHARE MODE");
    db.queryForList("SELECT version FROM monitoring_object_settings WHERE singleton FOR SHARE");
    db.queryForList("SELECT version FROM order_service_settings WHERE singleton FOR SHARE");
  }

  @Transactional
  public View save(UUID id,Command command) {
    if(command.action()!=null && command.action().mode()==Mode.BULK && !bulkEnabled)
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    String user=actor.getCurrentUserId();
    var row=load(user,id,true);
    String hash=digest(command);
    var receipt=db.query("""
        SELECT fingerprint,result_version FROM checklist_change_receipts WHERE draft_id=? AND operation_id=?
        """,(r,i)->hash.equals(r.getString(1)) && row.version()==r.getLong(2),id,command.operationId());
    if(!receipt.isEmpty()) {
      if(!receipt.getFirst()) throw stale();
      return row.view(null);
    }
    if(row.version()!=command.version()) throw stale();
    lockConfiguration();
    var view=build(user,row,command,true);
    if(view.confirmation()==null || !view.confirmation().equals(command.confirmation())) throw stale();
    String encoded=JSON.valueToTree(view.body()).toString();
    if(db.queryForObject("SELECT octet_length(?::jsonb::text)",Integer.class,encoded)>ChecklistContract.LIMITS.draftBytes())
      throw new ApiException(ErrorCode.INVALID_REQUEST,"Bản nháp vượt quá 2 MiB.");
    var action=command.action();
    if(action!=null && action.mode()==Mode.RESTORE ||
        !db.queryForObject("SELECT body=?::jsonb FROM order_drafts WHERE id=?",Boolean.class,encoded,id)) {
      UUID point=db.queryForObject("""
          INSERT INTO order_draft_recovery_points(draft_id,base_version,result_version,operation_type,
              schema_version,body,conversions,expires_at)
          SELECT id,version,version+1,?,schema_version,body,?::jsonb,now()+interval '24 hours'
          FROM order_drafts WHERE id=? RETURNING point_id
          """,UUID.class,action==null?"CHECKLISTS":action.mode().name(),
          action==null || action.bulk()==null ? "{}" : JSON.valueToTree(Map.of("code",action.bulk().code(),
              "targets",action.bulk().targets(),"fields",action.bulk().fields(),"overwrite",action.bulk().overwrite())).toString(),id);
      db.update("""
          INSERT INTO order_draft_recovery_files(draft_id,file_id,point_id)
          SELECT draft_id,file_id,? FROM order_draft_references WHERE draft_id=? AND status='LINKED'
          """,point,id);
      if(command.photos()!=null || action!=null && action.photoPoint()!=null)
        references.syncChecklist(id,Set.copyOf(Arrays.asList(JSON.convertValue(view.body().get("photoFileIds"),UUID[].class))),
            action==null?null:action.photoPoint());
      db.update("""
          UPDATE order_draft_recovery_points SET compact=true,
            body=body - ARRAY['preview','baseline','checklists','area','objects','serviceNames','poiCoverage',
                               'serviceApplications','customServiceRequests','pairReasons']
          WHERE point_id IN (SELECT point_id FROM order_draft_recovery_points
            WHERE draft_id=? AND schema_version=3 AND NOT compact ORDER BY result_version DESC OFFSET 10)
          """,id);
      if(db.update("""
          UPDATE order_drafts SET schema_version=3,version=version+1,body=?::jsonb,
            updated_at=now(),expires_at=now()+interval '30 days' WHERE id=? AND version=? AND expires_at>clock_timestamp()
          """,encoded,id,row.version())!=1) throw stale();
    }
    var result=load(user,id,false);
    db.update("""
        INSERT INTO checklist_change_receipts(draft_id,operation_id,fingerprint,result_version)
        VALUES (?,?,?,?)
        """,id,command.operationId(),hash,result.version());
    return result.view(null);
  }

  @Transactional
  public OrderDraft reopenServices(UUID id, long version) {
    String user = actor.getCurrentUserId();
    var row = load(user, id, true);
    if (row.version() != version) throw stale();
    var scope = row.body().deepCopy();
    scope.retain("area", "objects", "reasons", "catalogVersion", "serviceConfigVersion",
        "serviceApplications", "customServiceRequests", "pairReasons");
    scope.put("schemaVersion", 2).put("step", "SERVICES");
    String encoded = JSON.valueToTree(scope).toString();
    if (db.update("""
        UPDATE order_drafts SET schema_version=2, version=version+1, body=?::jsonb,
          updated_at=now(), expires_at=now()+interval '30 days'
        WHERE id=? AND user_id=? AND version=? AND status='ACTIVE' AND order_id IS NULL
          AND expires_at>clock_timestamp()
        """, encoded, id, user, version) != 1) throw stale();
    return db.query("""
        SELECT id,version,updated_at,expires_at,body FROM order_drafts WHERE id=? AND user_id=?
        """, (r, i) -> {
          try {
            return new OrderDraft(r.getObject(1, UUID.class), r.getLong(2),
                r.getTimestamp(3).toInstant(), r.getTimestamp(4).toInstant(),
                JSON.readValue(r.getString(5), OrderDraft.Body.class));
          } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException(ex);
          }
        }, id, user).stream().findFirst().orElseThrow(ChecklistDraftService::stale);
  }
}
