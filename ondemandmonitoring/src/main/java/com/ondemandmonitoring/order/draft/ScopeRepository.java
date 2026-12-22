package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalog;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Repository
@RequiredArgsConstructor
public class ScopeRepository {
  private final JdbcTemplate db;
  @org.springframework.beans.factory.annotation.Autowired(required=false)
  private DraftServices services;
  static final JsonMapper JSON =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  static String json(Object x) {
    return JSON.writeValueAsString(x);
  }

  public static String digest(Object x) {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(x)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public record Changes(
      List<UUID> added,
      List<UUID> removed,
      List<UUID> modified,
      boolean areaChanged,
      boolean confirmationsChanged,
      ScopeServices.Delta applications) {}

  public record Entry(UUID id, int revision, Instant createdAt, String reason, Changes changes) {}

  public record Snapshot(
      Entry entry,
      Body body,
      ObjectCatalog.Selection catalog,
      MonitoringAreaService.Result assessment,
      DraftGeometry.Report report,
      ScopeServices.Manifest serviceSnapshot) {}

  static Map<UUID, Item> items(Body b) {
    return b.objects().stream()
        .collect(
            Collectors.toMap(
                Item::id,
                x -> x,
                (a, c) -> {
                  throw new ApiException(ErrorCode.INVALID_REQUEST);
                },
                LinkedHashMap::new));
  }

  static Changes diff(Body old, Body next) {
    Map<UUID, Item> a = old == null ? Map.of() : items(old), b = items(next);
    boolean v2=next.v2() || (old!=null && old.v2());
    var delta=ScopeServices.diff(old,next);
    var affected=ScopeServices.affected(old,next,delta);
    return new Changes(
        b.keySet().stream().filter(x -> !a.containsKey(x)).toList(),
        a.keySet().stream().filter(x -> !b.containsKey(x)).toList(),
        b.keySet().stream()
            .filter(x -> a.containsKey(x) && (affected.contains(x) || (v2
                ? !ScopeServices.canonical(a.get(x)).equals(ScopeServices.canonical(b.get(x)))
                : !digest(a.get(x)).equals(digest(b.get(x))))))
            .toList(),
        old == null || (v2 ? !ScopeServices.canonical(old.area()).equals(ScopeServices.canonical(next.area()))
            : !digest(old.area()).equals(digest(next.area()))),
        old != null && (v2 ? !ScopeServices.canonical(old.reasons()).equals(ScopeServices.canonical(next.reasons()))
            : !old.reasons().equals(next.reasons())),v2?delta:null);
  }

  UUID head(String order) {
    return db
        .query(
            "select current_id from order_scope_heads where order_id=?",
            (r, i) -> r.getObject(1, UUID.class),
            order)
        .stream()
        .findFirst()
        .orElse(null);
  }

  private Entry entry(java.sql.ResultSet r) throws java.sql.SQLException {
    return new Entry(
        r.getObject("id", UUID.class),
        r.getInt("revision"),
        r.getTimestamp("created_at").toInstant(),
        r.getString("reason"),
        JSON.readValue(r.getString("changes"), Changes.class));
  }

  List<Entry> history(String order) {
    return db.query(
        "select id,revision,created_at,reason,changes from order_scope_revisions where order_id=?"
            + " order by revision desc",
        (r, i) -> entry(r),
        order);
  }

  Snapshot read(String order, UUID id) {
    return db
        .query(
            "select * from order_scope_revisions where order_id=? and id=?",
            (r, i) -> {
                var body=JSON.readValue(r.getString("body"), Body.class);
                return new Snapshot(
                    entry(r),
                    body,
                    JSON.readValue(r.getString("catalog"), ObjectCatalog.Selection.class),
                    JSON.readValue(r.getString("assessment"), MonitoringAreaService.Result.class),
                    JSON.readValue(r.getString("report"), DraftGeometry.Report.class),
                    body.v2()?JSON.readValue(r.getString("service_snapshot"), ScopeServices.Manifest.class):null);
            },
            order,
            id)
        .stream()
        .findFirst()
        .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  String replay(UUID draft, String actor, UUID key, String hash) {
    db.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))", actor + "/" + key);
    var rows =
        db.queryForList(
            "select * from order_scope_submissions where actor_id=? and (draft_id=? or"
                + " request_key=?)",
            actor,
            draft,
            key);
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    if (rows.size() != 1
        || !draft.equals(row.get("draft_id"))
        || !key.equals(row.get("request_key"))
        || !hash.equals(row.get("request_hash")))
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return (String) row.get("order_id");
  }

  void submitted(
      String order, UUID revision, String actor, String reason, UUID draft, UUID key, String hash) {
    db.update(
        "insert into"
            + " order_scope_submissions(id,order_id,revision_id,actor_id,reason,draft_id,request_key,request_hash)"
            + " values(?,?,?,?,?,?,?,?)",
        UUID.randomUUID(),
        order,
        revision,
        actor,
        reason,
        draft,
        key,
        hash);
    if (draft != null
        && db.update(
                "update order_drafts set"
                    + " status='CONVERTED',order_id=?,base_scope_revision_id=?,updated_at=now()"
                    + " where id=? and user_id=? and status='ACTIVE'",
                order,
                revision,
                draft,
                actor)
            != 1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
  }

  void lock(UUID draft, String actor) {
    if (db.queryForList(
            "select id from order_drafts where id=? and user_id=? for update", draft, actor)
        .isEmpty()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
  }

  static String fingerprint(Body body) {
    if(body.v2()) return ScopeServices.fingerprint(body);
    return digest(List.of(body.area(), body.objects(), body.reasons()));
  }

  UUID append(
      String order,
      String actor,
      String reason,
      Snapshot previous,
      Body body,
      ObjectCatalog.Selection selection,
      MonitoringAreaService.Result assessment,
      DraftGeometry.Report report) {
    return append(order,actor,reason,previous,body,selection,assessment,report,null);
  }

  UUID append(String order,String actor,String reason,Snapshot previous,Body body,
              ObjectCatalog.Selection selection,MonitoringAreaService.Result assessment,
              DraftGeometry.Report report,java.util.function.Consumer<UUID> beforeHead) {
    var base = previous == null ? null : previous.entry().id();
    if (!Objects.equals(base, head(order))) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    require(previous==null || !previous.body().v2() || body.v2(),"Không thể hạ phiên bản phạm vi.");
    if(body.v2()) {
      require(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),
          "Cần giao dịch khi ghi phạm vi dịch vụ.");
      DraftValidator.schema(body);
      require(body.step()==Step.SERVICES_READY,"Chưa xác nhận dịch vụ.");
    }
    String hash = fingerprint(body);
    if (beforeHead==null && previous != null && hash.equals(fingerprint(previous.body()))) return base;
    var manifest=body.v2()?ScopeServices.freeze(db,services,body,order,actor):null;
    UUID revision = UUID.randomUUID();
    var point =
        MonitoringAreaService.representativePoint(
            MonitoringAreaService.parse(body.area().coverageArea()));
    var params=new ArrayList<Object>(Arrays.asList(
        revision,
        order,
        previous == null ? 1 : previous.entry().revision() + 1,
        actor,
        reason,
        hash,
        json(body.area().coverageArea()),
        point.getX(),
        point.getY(),
        json(body),
        json(selection),
        json(assessment),
        json(report),
        json(diff(previous == null ? null : previous.body(), body))));
    if(body.v2()) params.add(json(manifest));
    db.update("""
        insert into order_scope_revisions(id,order_id,revision,actor_id,reason,fingerprint,area,point,body,catalog,assessment,report,changes%s)
        values(?,?,?,?,?,?,ST_SetSRID(ST_GeomFromGeoJSON(?),4326),ST_SetSRID(ST_MakePoint(?,?),4326),?::jsonb,?::jsonb,?::jsonb,?::jsonb,?::jsonb%s)
        """.formatted(body.v2()?",fingerprint_version,service_snapshot":"",body.v2()?",2,?::jsonb":""),params.toArray());
    var files=DraftRecovery.files(body);
    if(body.v2() && !files.isEmpty()) {
      var authorized=db.queryForList("""
          select r.file_id from order_draft_references r join order_drafts d on d.id=r.draft_id
          where r.file_id in (select value::uuid from jsonb_array_elements_text(?::jsonb))
            and ((d.user_id=? and r.status='LINKED' and d.status='ACTIVE'
            and d.expires_at>now() and (d.order_id is null or d.order_id=?))
            or exists(select from order_scope_files f where f.file_id=r.file_id and f.order_id=?))
          order by r.file_id for share of r
          """,UUID.class,json(files),actor,order,order);
      require(files.equals(new HashSet<>(authorized)),"Ảnh không thuộc phạm vi.");
    }
    db.batchUpdate("insert into order_scope_files(file_id,order_id) values(?,?) on conflict(file_id) do nothing",
        files.stream().map(file -> new Object[]{file,order}).toList());
    db.batchUpdate("insert into order_reference_revision_links(revision_id,file_id) values(?,?)",
        files.stream().map(file -> new Object[]{revision,file}).toList());
    var existing = previous == null ? Set.<UUID>of() : items(previous.body()).keySet();
    var added = body.objects().stream().map(Item::id).filter(id -> !existing.contains(id)).toList();
    if (!added.isEmpty()) {
      int inserted = db.update("""
          insert into order_monitoring_objects(object_id,order_id)
          select value::uuid,? from jsonb_array_elements_text(?::jsonb)
          order by value::uuid on conflict do nothing
          """,order,json(added));
      require(inserted==added.size(),"Mã đối tượng đã được sử dụng.");
    }
    var versions=new ArrayList<Object[]>();
    var photos=new ArrayList<Object[]>();
    int index = 0;
    for (var item : body.objects()) {
      var origin =
          report.zones().stream()
              .filter(z -> z.id().equals(item.id()))
              .map(DraftGeometry.Zone::origin)
              .filter(Objects::nonNull)
              .findFirst()
              .orElse(null);
      versions.add(new Object[]{order,revision,item.id(),item.parentId(),index++,json(item),json(origin),
          json(item.geometry() == null ? body.area().coverageArea() : item.geometry())});
      for (var file : item.referenceIds()) photos.add(new Object[]{order,revision,item.id(),file});
    }
    db.batchUpdate("""
insert into order_monitoring_object_versions(order_id,revision_id,object_id,parent_id,sort_index,item,origin,boundary,area_m2,perimeter_m)
select ?,?,?,?,?,?::jsonb,?::jsonb,g,ST_Area(g::geography),ST_Perimeter(g::geography) from (select ST_SetSRID(ST_GeomFromGeoJSON(?),4326) g) a
""",versions);
    db.batchUpdate("insert into order_scope_object_photos(order_id,revision_id,object_id,file_id) values(?,?,?,?)",photos);
    if (body.v2()) {
      ScopeServices.write(db,order,revision,body,manifest);
      db.queryForList("select odms_review_scope(?)", revision);
    }
    var relations=new ArrayList<Object[]>();
    for (var pair : report.pairs()) {
      var explanation = pair.signature() == null ? null : body.reasons().get(pair.signature());
      relations.add(new Object[]{revision,pair.a(),pair.b(),pair.a(),pair.b(),json(pair),
          explanation,explanation == null ? null : actor});
    }
    db.batchUpdate("insert into order_monitoring_object_relations"
        + " values(?,least(?::uuid,?::uuid),greatest(?::uuid,?::uuid),?::jsonb,?,?)",relations);
    if(beforeHead!=null) beforeHead.accept(revision);
    if (base == null) db.update("insert into order_scope_heads values(?,?)", order, revision);
    else if (db.update(
            "update order_scope_heads set current_id=? where order_id=? and current_id=?",
            revision,
            order,
            base)
        != 1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return revision;
  }
}
