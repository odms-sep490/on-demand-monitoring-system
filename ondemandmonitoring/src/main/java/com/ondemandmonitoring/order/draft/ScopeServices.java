package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;
import static com.ondemandmonitoring.order.draft.ScopeRepository.*;

import com.ondemandmonitoring.order.draft.OrderDraft.Body;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** The only mutable inputs to a service revision are read while the settings row is locked. */
public final class ScopeServices {
  private ScopeServices() {}

  public record Frozen(Profile service, Compatibility compatibility, Link link,
      List<DraftServices.Output> outputs, Map<UUID,Rule> exceptions) {}
  public record Manifest(long configVersion, Map<UUID,Frozen> applications) {}
  public record Delta(List<UUID> added,List<UUID> removed,List<UUID> modified) {
    boolean affects(UUID id) {
      return added.contains(id) || removed.contains(id) || modified.contains(id);
    }
  }

  static Manifest freeze(JdbcTemplate db,DraftServices services,Body body,String order,String actor) {
    require(services!=null && body.step()==OrderDraft.Step.SERVICES_READY,"Chưa xác nhận dịch vụ.");
    require(!db.queryForList("select version from order_service_settings where singleton and version=? for share",
        Long.class,body.serviceConfigVersion()).isEmpty(),"Cấu hình dịch vụ đã thay đổi.");
    // A separated request may outlive its source. Trust only the recorded lineage
    // in this customer's saved draft or the same order's prior revisions.
    for(var request:body.customServiceRequests()) if(request.sourceRequestId()!=null) {
      require(Boolean.TRUE.equals(db.queryForObject("""
          select exists(
            select from order_custom_service_requests where order_id=? and request_id=?
              and request->>'sourceRequestId'=?
            union all
            select from order_drafts d, jsonb_array_elements(d.body->'customServiceRequests') q
             where d.user_id=? and d.status='ACTIVE' and d.expires_at>now()
             and (d.order_id is null or d.order_id=?) and q->>'requestId'=? and q->>'sourceRequestId'=?
          )
          """,Boolean.class,order,request.requestId(),request.sourceRequestId().toString(),actor,order,
          request.requestId().toString(),request.sourceRequestId().toString())),"Nguồn yêu cầu không hợp lệ.");
    }
    var baseline=new OrderDraft(null,0,null,null,body);
    var catalog=services.validatedCatalog(body,baseline,order);
    var outputs=new HashMap<String,DraftServices.Output>();
    for(var output:services.customOutputs()) outputs.put(output.id(),output);
    var objects=items(body);
    var entries=new LinkedHashMap<UUID,Frozen>();
    for(var app:body.serviceApplications()) {
      var type=objects.get(app.objectId()).typeCode();
      var option=app.serviceId()==null ? null : catalog.options(type).stream()
          .filter(o->o.profile().id().equals(app.serviceId())).findFirst().orElseThrow();
      var link=option==null ? null : catalog.matrix().getOrDefault(type,Map.of()).get(app.serviceId());
      var exceptions=new LinkedHashMap<UUID,Rule>();
      if(option!=null) for(var other:body.serviceApplications()) {
        if(!other.objectId().equals(app.objectId()) || other.serviceId()==null
            || other.serviceId().equals(app.serviceId())) continue;
        catalog.exception(app.serviceId(),other.serviceId()).ifPresent(rule->exceptions.put(other.applicationId(),rule));
      }
      entries.put(app.applicationId(),new Frozen(option==null?null:option.profile(),
          option==null?null:option.compatibility(),link,
          app.outputIds().stream().map(id->Objects.requireNonNull(outputs.get(id.toString()))).toList(),exceptions));
    }
    return new Manifest(catalog.settings().version(),entries);
  }

  // Only unordered collections are sorted. Coordinates and point positions carry meaning.
  private static Object normalize(Object value,String key) {
    if(value instanceof String text) return text.strip().replaceAll("(?U)\\s+"," ");
    if(value instanceof Map<?,?> map) {
      var result=new TreeMap<String,Object>();
      map.forEach((k,v)->result.put(k.toString(),normalize(v,k.toString())));
      return result;
    }
    if(value instanceof List<?> list) {
      var stream=list.stream().map(v->normalize(v,""));
      return switch(key) {
        case "referenceIds","outputIds","focusPoints","pairReasons" -> stream.sorted(Comparator.comparing(ScopeRepository::json)).toList();
        default -> stream.toList();
      };
    }
    return value;
  }

  static String canonical(Object value) {
    return digest(normalize(JSON.readValue(json(value),Object.class),""));
  }

  static Map<String,String> contents(Body body) {
    var result=new TreeMap<String,String>();
    if(body==null || !body.v2()) return result;
    for(var a:body.serviceApplications()) {
      var request=body.customServiceRequests().stream()
          .filter(r->r.requestId().equals(a.customRequestId())).toList();
      var reasons=body.pairReasons().stream().filter(p->p.a().equals(a.applicationId())
          || p.b().equals(a.applicationId())).toList();
      result.put(a.applicationId().toString(),canonical(Map.of("app",a,"request",request,"pairReasons",reasons)));
    }
    return result;
  }

  static String fingerprint(Body body) {
    var objects=new TreeMap<String,String>();
    for(var item:body.objects()) objects.put(item.id().toString(),canonical(item));
    return digest(List.of(2,canonical(body.area()),objects,canonical(body.reasons()),contents(body)));
  }

  static Delta diff(Body old,Body next) {
    var a=contents(old);
    var b=contents(next);
    return new Delta(
        b.keySet().stream().filter(k->!a.containsKey(k)).map(UUID::fromString).toList(),
        a.keySet().stream().filter(k->!b.containsKey(k)).map(UUID::fromString).toList(),
        b.keySet().stream().filter(k->a.containsKey(k)&&!a.get(k).equals(b.get(k))).map(UUID::fromString).toList());
  }

  static Set<UUID> affected(Body old, Body next, Delta delta) {
    var ids=new HashSet<UUID>();
    for(var b:Arrays.asList(old,next)) if(b!=null && b.v2())
      for(Application app:b.serviceApplications()) if(delta.affects(app.applicationId())) ids.add(app.objectId());
    return ids;
  }

  static void write(JdbcTemplate db, String order, UUID revision, Body body, Manifest manifest) {
    // Keep parents ahead of children within the caller's revision transaction.
    var requestIds = new ArrayList<Object[]>();
    var requests = new ArrayList<Object[]>();
    var requestPhotos = new ArrayList<Object[]>();
    for(var request:body.customServiceRequests()) {
      requestIds.add(new Object[]{request.requestId(),order});
      requests.add(new Object[]{order,revision,request.requestId(),json(request)});
      for(var file:request.referenceIds())
        requestPhotos.add(new Object[]{order,revision,request.requestId(),file});
    }
    var applicationIds = new ArrayList<Object[]>();
    var applications = new ArrayList<Object[]>();
    var outputs = new ArrayList<Object[]>();
    var points = new ArrayList<Object[]>();
    var photos = new ArrayList<Object[]>();
    for(var a:body.serviceApplications()) {
      var id=a.applicationId();
      var key=a.sourceType()+":"+Objects.requireNonNullElse(a.serviceId(),a.customRequestId());
      applicationIds.add(new Object[]{id,order,key});
      applications.add(new Object[]{order,revision,id,a.objectId(),a.sourceType().name(),
          a.serviceId(),a.customRequestId(),json(a)});
      for(var output:manifest.applications().get(id).outputs())
        outputs.add(new Object[]{revision,id,UUID.fromString(output.id()),json(output),a.sourceType().name()});
      for(var p:a.focusPoints())
        points.add(new Object[]{revision,id,p.id(),p.description(),p.position(),p.longitude(),p.latitude()});
      for(var file:a.referenceIds())
        photos.add(new Object[]{order,revision,id,file});
    }
    db.batchUpdate("insert into order_service_request_ids values(?,?) on conflict do nothing",requestIds);
    db.batchUpdate("insert into order_custom_service_requests values(?,?,?,?::jsonb)",requests);
    db.batchUpdate("insert into order_custom_service_request_photos values(?,?,?,?)",requestPhotos);
    db.batchUpdate("insert into order_service_application_ids values(?,?,?) on conflict do nothing",applicationIds);
    db.batchUpdate("""
        insert into order_object_services(order_id,revision_id,application_id,object_id,source_type,
            service_id,custom_request_id,application) values(?,?,?,?,?,?,?,?::jsonb)
        """,applications);
    db.batchUpdate("insert into order_object_service_deliverables values(?,?,?,?::jsonb,?)",outputs);
    db.batchUpdate("insert into order_object_service_focus_points values(?,?,?,?,?,ST_SetSRID(ST_MakePoint(?,?),4326))",points);
    db.batchUpdate("insert into order_object_service_photos values(?,?,?,?)",photos);
  }
}
