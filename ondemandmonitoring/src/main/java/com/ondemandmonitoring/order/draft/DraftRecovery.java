package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.OrderDraft.*;
import static com.ondemandmonitoring.order.objectservice.ObjectServiceContract.*;

import com.ondemandmonitoring.common.exception.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

/** Runs inside the owning draft service transaction. Never accepts a client recovery body. */
@RequiredArgsConstructor
public final class DraftRecovery {
  private final JdbcTemplate db;
  private final OrderDraftRepository drafts;

  public enum Operation { CHANGE, RESTORE, BULK }
  public record Change(@Positive long version, @NotNull Operation operation,
      @Valid Body body, UUID convertId, UUID operationId, String confirmation,@Valid BulkSelection bulk) {
    public Change(long version,Operation operation,Body body,UUID convertId,UUID operationId,String confirmation) {
      this(version,operation,body,convertId,operationId,confirmation,null);
    }
  }
  record Point(long base,long result,String type,Instant expires,Body body) {}
  public record Delta(int kept,int added,int changed,int removed) {}
  public record Edit(String objectName,String field,String before,String after) {}
  public record Impact(long version, String operationType, String confirmation,
      Long baseVersion, Instant expiresAt, boolean editedSince, boolean replacing,
      Delta objects, Delta applications, Delta requests, Delta photos, Delta points,
      int outputLinksRemoved, int reasonsRemoved, List<String> targets,
      int totalApplications, int totalPhotos, ValidationResult validation,
      int photoLinksRemoved, List<Edit> edits, boolean canApply,BulkSelection.Summary bulk) {}

  void lock(String owner, UUID id) {
    if (db.queryForList("""
        select id from order_drafts where id=? and user_id=? and status='ACTIVE'
          and schema_version=2 and expires_at>clock_timestamp() for update
        """,UUID.class,id,owner).isEmpty()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
  }

  Point point(UUID id) {
    return db.query("""
        select * from order_draft_recovery_points where draft_id=? and expires_at>clock_timestamp()
        """,(r,i)->new Point(r.getLong("base_version"),r.getLong("result_version"),
          r.getString("operation_type"),r.getTimestamp("expires_at").toInstant(),
          OrderDraftRepository.decode(r.getString("body"))),id).stream().findFirst().orElse(null);
  }

  void clear(UUID id) {
    db.update("delete from order_draft_recovery_points where draft_id=?",id);
  }

  void capture(OrderDraft before,String type) {
    UUID id=before.id();
    clear(id);
    int count=db.update("""
        insert into order_draft_recovery_points
          (draft_id,base_version,result_version,operation_type,schema_version,body,conversions,expires_at)
        select id,version,version+1,?,schema_version,body,
          coalesce((select jsonb_object_agg(o.object_id::text,o.converted_at)
            from order_draft_object_origins o where o.draft_id=d.id and o.osm_key is not null),'{}'::jsonb),
          least(expires_at,now()+interval '24 hours')
        from order_drafts d where id=? and version=? and expires_at>clock_timestamp()
        """,type,id,before.version());
    if (count!=1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    int pinned=db.update("""
        insert into order_draft_recovery_files(draft_id,file_id)
        select draft_id,file_id from order_draft_references where draft_id=? and status='LINKED'
        """,id);
    if (pinned!=files(before.body()).size()) throw new ApiException(ErrorCode.INVALID_REQUEST);
  }

  void prepareRestore(UUID id,Point point) {
    // Original geometry, split parent and OSM identity never change. Only conversion is mutable.
    db.update("""
        update order_draft_object_origins o set converted_at=(p.conversions->>o.object_id::text)::timestamptz
        from order_draft_recovery_points p where o.draft_id=? and p.draft_id=o.draft_id
          and jsonb_exists(p.conversions,o.object_id::text)
        """,id);
    int count=db.update("""
        update order_draft_references r set status='LINKED',changed_at=now()
        from order_draft_recovery_files f where f.draft_id=? and r.draft_id=f.draft_id
          and r.file_id=f.file_id and r.status in ('DETACHED','LINKED')
        """,id);
    if (count!=files(point.body()).size()) throw new ApiException(ErrorCode.INVALID_REQUEST);
  }

  boolean replay(OrderDraft current,Change change,String fingerprint) {
    return db.query("""
        select result_version,fingerprint from order_draft_change_receipts where draft_id=? and operation_id=?
        """,(r,i)->{
          if (r.getLong(1)!=current.version() || !fingerprint.equals(r.getString(2)))
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
          return true;
        },current.id(),change.operationId()).stream().findFirst().orElse(false);
  }

  void receipt(OrderDraft saved,Change request,String fingerprint) {
    db.update("""
        insert into order_draft_change_receipts(draft_id,operation_id,fingerprint,result_version)
        values(?,?,?,?) on conflict(draft_id) do update set operation_id=excluded.operation_id,
          fingerprint=excluded.fingerprint,result_version=excluded.result_version
        """,saved.id(),request.operationId(),fingerprint,saved.version());
  }

  String fingerprint(UUID id,Change change) {
    return DraftGeometry.digest(id+"|"+change.version()+"|"+change.operation()+"|"+change.convertId()
        +"|"+change.confirmation()+"|"+change.bulk()+"|"+(change.body()==null?"":drafts.encode(change.body())));
  }

  private static <T> Map<UUID,T> index(List<T> items, Function<T,UUID> key) {
    Map<UUID,T> result=new LinkedHashMap<>();
    for (T item:items) result.put(key.apply(item),item);
    return result;
  }

  static Set<UUID> files(Body body) {
    Set<UUID> ids=new HashSet<>();
    body.objects().forEach(o->ids.addAll(o.referenceIds()));
    if(body.v2()) {
      body.serviceApplications().forEach(a->ids.addAll(a.referenceIds()));
      body.customServiceRequests().forEach(r->ids.addAll(r.referenceIds()));
    }
    return ids;
  }

  private static Set<String> links(Body body,boolean outputs) {
    Set<String> result=new HashSet<>();
    if (!outputs) {
      body.objects().forEach(o->o.referenceIds().forEach(f->result.add("o"+o.id()+f)));
      body.customServiceRequests().forEach(r->r.referenceIds().forEach(f->result.add("r"+r.requestId()+f)));
    }
    for(var a:body.serviceApplications())
      for(var id:outputs?a.outputIds():a.referenceIds()) result.add("a"+a.applicationId()+id);
    return result;
  }

  private static Map<UUID,FocusPoint> points(Body body) {
    return index(body.serviceApplications().stream().flatMap(a->a.focusPoints().stream()).toList(),FocusPoint::id);
  }

  private static boolean sameShape(Map<String,Object> a,Map<String,Object> b) {
    return Objects.equals(a,b) || (a!=null && b!=null
        && DraftGeometry.parse(a).equalsExact(DraftGeometry.parse(b)));
  }

  static String risk(Body before,Body after,UUID convertId) {
    if (convertId!=null) return "CONVERT";
    if (!sameShape(before.area().coverageArea(),after.area().coverageArea())) return "AREA";
    var items=index(after.objects(),Item::id);
    for (var item:before.objects()) {
      var next=items.get(item.id());
      if (next==null) return after.objects().stream().anyMatch(o->item.id().equals(o.splitFrom()))?"SPLIT":"REMOVE_OBJECT";
      if (!sameShape(item.geometry(),next.geometry()) || !item.typeCode().equals(next.typeCode())) return "OBJECT";
    }
    if (!index(after.serviceApplications(),Application::applicationId).keySet().containsAll(
        index(before.serviceApplications(),Application::applicationId).keySet())) return "REMOVE_SERVICE";
    if (!index(after.customServiceRequests(),CustomRequest::requestId).keySet().containsAll(
        index(before.customServiceRequests(),CustomRequest::requestId).keySet())) return "REMOVE_REQUEST";
    if (!links(after,false).containsAll(links(before,false))) return "REMOVE_PHOTO";
    if (!points(after).keySet().containsAll(points(before).keySet())) return "REMOVE_POINT";
    if (!links(after,true).containsAll(links(before,true))) return "REMOVE_OUTPUT";
    if (after.serviceApplications().size()>before.serviceApplications().size()+1) return "BULK";
    return null;
  }

  private static int lost(Set<?> a,Set<?> b) {
    return (int)a.stream().filter(k->!b.contains(k)).count();
  }

  private static Delta delta(Map<?,?> a,Map<?,?> b) {
    int kept=(int)a.entrySet().stream().filter(e->e.getValue().equals(b.get(e.getKey()))).count();
    int removed=lost(a.keySet(),b.keySet());
    return new Delta(kept,lost(b.keySet(),a.keySet()),a.size()-removed-kept,removed);
  }

  private static void compare(List<Edit> edits,String name,String field,String before,String after) {
    if (!Objects.toString(before,"").equals(Objects.toString(after,"")))
      edits.add(new Edit(name,field,before,after));
  }

  Impact impact(OrderDraft current,Body next,UUID convertId,Point point,boolean restore,ValidationResult validation) {
    return impact(current,next,convertId,point,restore,validation,null,null);
  }

  Impact impact(OrderDraft current,Body next,UUID convertId,Point point,boolean restore,ValidationResult validation,
      BulkSelection command,BulkSelection.Summary bulk) {
    var old=current.body();
    String type=restore?"RESTORE":Objects.requireNonNullElse(risk(old,next,convertId),"CHANGE");
    if (command!=null) type="BULK_"+command.mode();
    var left=index(old.objects(),Item::id);
    var right=index(next.objects(),Item::id);
    var a=index(old.serviceApplications(),Application::applicationId);
    var b=index(next.serviceApplications(),Application::applicationId);
    var x=index(old.customServiceRequests(),CustomRequest::requestId);
    var y=index(next.customServiceRequests(),CustomRequest::requestId);
    var affected=new LinkedHashSet<UUID>();
    for (var list:List.of(old,next)) {
      for (var item:list.objects())
        if (!Objects.equals(left.get(item.id()),right.get(item.id())) || item.id().equals(convertId)
            || !old.area().equals(next.area())) affected.add(item.id());
      for (var app:list.serviceApplications())
        if (!Objects.equals(a.get(app.applicationId()),b.get(app.applicationId()))
            || !Objects.equals(x.get(app.customRequestId()),y.get(app.customRequestId()))) affected.add(app.objectId());
    }
    var targets=affected.stream().map(id->right.getOrDefault(id,left.get(id)).name()).toList();
    var edits=new ArrayList<Edit>();
    compare(edits,"","address",old.area().address(),next.area().address());
    for (var item:left.values()) {
      var other=right.get(item.id());
      compare(edits,item.name(),"object",item.name(),other==null?null:other.name());
      compare(edits,item.name(),"description",item.description(),other==null?null:other.description());
    }
    for (var app:a.values()) {
      var other=b.get(app.applicationId());
      var name=left.get(app.objectId()).name();
      if(other!=null && !app.objectId().equals(other.objectId()) && right.containsKey(other.objectId()))
        compare(edits,name,"allocation",name,right.get(other.objectId()).name());
      compare(edits,name,"notes",app.notes(),other==null?null:other.notes());
      compare(edits,name,"reason",app.reason(),other==null?null:other.reason());
      compare(edits,name,"purpose",app.purpose(),other==null?null:other.purpose());
      compare(edits,name,"focus",app.focusArea(),other==null?null:other.focusArea());
      compare(edits,name,"result",app.expectedResult(),other==null?null:other.expectedResult());
    }
    for (var request:x.values()) {
      var other=y.get(request.requestId());
      compare(edits,"","request",request.name(),other==null?null:other.name());
      compare(edits,request.name(),"description",request.description(),other==null?null:other.description());
      compare(edits,request.name(),"purpose",request.purpose(),other==null?null:other.purpose());
      compare(edits,request.name(),"result",request.expectedResult(),other==null?null:other.expectedResult());
    }
    var photos=files(old);
    var after=files(next);
    String confirmation=DraftGeometry.digest(current.id()+"|"+current.version()+"|"+type+"|"+convertId
        +"|"+(point==null?"":point.result())+"|"+command+"|"+drafts.encode(next));
    return new Impact(current.version(),type,confirmation,point==null?null:point.base(),
        point==null?null:point.expires(),restore&&current.version()>point.result(),!restore&&point!=null,
        delta(left,right),delta(a,b),delta(x,y),
        new Delta(photos.size()-lost(photos,after),lost(after,photos),0,lost(photos,after)),
        delta(points(old),points(next)),lost(links(old,true),links(next,true)),
        lost(new HashSet<>(old.pairReasons()),new HashSet<>(next.pairReasons())),targets,b.size(),after.size(),validation,
        lost(links(old,false),links(next,false)),edits,DraftServices.blocking(next,validation,restore?next:old).isEmpty()
          && (bulk==null||bulk.allowed()),bulk);
  }
}
