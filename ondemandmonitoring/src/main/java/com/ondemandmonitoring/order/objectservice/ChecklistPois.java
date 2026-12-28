package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.ChecklistContract.LIMITS;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.objectservice.ChecklistContract.Role;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

public final class ChecklistPois {
  private ChecklistPois() {}
  private static final ObjectMapper JSON = new ObjectMapper();
  public enum Kind { WHOLE, POINT, LINE, POLYGON, RELATIVE }
  public enum Sharing { SHARED, SEPARATE, MANAGER }
  public record Link(@NotNull UUID applicationId, @Size(max=20) String code,
                     @NotNull Role role, @NotNull Sharing sharing) {}
  public record Poi(@NotNull UUID id, @NotNull UUID objectId, @NotNull Kind kind,
      @NotNull @Size(max=100) List<@NotNull @Size(min=2,max=2) List<@NotNull Double>> vertices,
      @Size(max=500) String description, @Size(max=60) String floor, @Size(max=80) String direction,
      @NotEmpty @Size(max=150) List<@Valid @NotNull Link> links) {}
  record Binding(UUID id, Role role, Sharing sharing, UUID separate) {}

  public static List<Poi> legacy(List<Application> applications) {
    var pois=new ArrayList<Poi>();
    for (var a:applications) for (var p:a.focusPoints())
      pois.add(new Poi(p.id(),a.objectId(),Kind.POINT,List.of(List.of(p.longitude(),p.latitude())),
          p.description(),null,null,List.of(new Link(a.applicationId(),null,Role.PRIORITY,Sharing.SHARED))));
    return pois;
  }

  static List<Binding> bindings(List<Poi> pois, UUID app, String code) {
    var found=new ArrayList<Binding>();
    for (var p:pois) for (var l:p.links())
      if (l.applicationId().equals(app) && (l.code()==null || l.code().equals(code)))
        found.add(new Binding(p.id(),l.role(),l.sharing(),l.sharing()==Sharing.SHARED?null:app));
    found.sort(Comparator.comparing(Binding::id));
    return found;
  }

  private static void require(boolean valid) {
    if (!valid) throw new ApiException(ErrorCode.INVALID_REQUEST,"Vị trí quan sát hoặc liên kết không hợp lệ.");
  }

  public static Map<UUID,String> validate(JdbcTemplate db, OrderDraft.Body body, List<Poi> pois,
      List<Poi> previous, Set<String> warnings) {
    var apps=new HashMap<UUID,UUID>();
    body.serviceApplications().forEach(a->apps.put(a.applicationId(),a.objectId()));
    var owners=new HashMap<UUID,UUID>();
    previous.forEach(p->owners.put(p.id(),p.objectId()));
    var ids=new HashSet<UUID>();
    var perObject=new HashMap<UUID,Integer>();
    var perApp=new HashMap<UUID,Integer>();
    var geometries=new ArrayList<Map<String,Object>>();
    var coverage=new TreeMap<UUID,String>();
    limit(pois.size(),LIMITS.pointsPerOrder(),warnings);
    for (var p:pois) {
      require(ids.add(p.id()) && p.objectId().equals(owners.getOrDefault(p.id(),p.objectId())));
      limit(perObject.merge(p.objectId(),1,Integer::sum),LIMITS.pointsPerObject(),warnings);
      var linked=new HashMap<UUID,Set<String>>();
      require(!p.links().isEmpty());
      for (var link:p.links()) {
        require(p.objectId().equals(apps.get(link.applicationId())));
        var codes=linked.computeIfAbsent(link.applicationId(),ignored->new HashSet<>());
        require(codes.isEmpty() || link.code()!=null && !codes.contains(null));
        require(codes.add(link.code()));
        if(codes.size()==1) limit(perApp.merge(link.applicationId(),1,Integer::sum),LIMITS.pointsPerService(),warnings);
        if (link.sharing()==Sharing.MANAGER) warnings.add("POI_REVIEW_WARNING");
      }
      var v=p.vertices();
      for (var pair:v) require(pair.size()==2 && Math.abs(pair.get(0))<=180 && Math.abs(pair.get(1))<=90);
      if (p.kind()==Kind.WHOLE || p.kind()==Kind.RELATIVE) {
        require(v.isEmpty());
        if (p.kind()==Kind.RELATIVE) require(java.util.stream.Stream.of(p.description(),p.direction(),p.floor())
            .anyMatch(s->s!=null&&!s.isBlank()));
        coverage.put(p.id(),p.kind().name());
        continue;
      }
      Map<String,Object> geo;
      if (p.kind()==Kind.POINT) {
        require(v.size()==1);
        geo=Map.of("type","Point","coordinates",v.getFirst());
      } else if (p.kind()==Kind.LINE) {
        require(v.size()>=2);
        limit(v.size(),LIMITS.lineVertices(),warnings);
        geo=Map.of("type","LineString","coordinates",v);
      } else {
        require(v.size()>=3 && !v.getFirst().equals(v.getLast()));
        limit(v.size(),LIMITS.polygonVertices(),warnings);
        var ring=new ArrayList<>(v);
        ring.add(v.getFirst());
        geo=Map.of("type","Polygon","coordinates",List.of(ring));
      }
      geometries.add(Map.of("id",p.id(),"owner",p.objectId(),"geometry",geo));
    }
    if (!geometries.isEmpty()) {
      var shapes=new HashMap<UUID,Object>();
      body.objects().forEach(o->shapes.put(o.id(),"WHOLE_AREA".equals(o.typeCode())?body.area().coverageArea():o.geometry()));
      db.query("""
          WITH args AS MATERIALIZED (SELECT ST_GeomFromGeoJSON(?::jsonb) zone, ?::jsonb shapes)
          SELECT p->>'id',odms_poi_coverage(zone,ST_GeomFromGeoJSON(shapes->(p->>'owner')),
              ST_GeomFromGeoJSON(p->'geometry'))
          FROM args,jsonb_array_elements(?::jsonb) p
          """,rs->{
            var status=rs.getString(2);
            if ("NEAR".equals(status)) warnings.add("POI_NEAR_WARNING");
            else if ("REVIEW".equals(status)) warnings.add("POI_REVIEW_WARNING");
            else if (!"INSIDE".equals(status)) throw new ApiException(ErrorCode.INVALID_REQUEST,
                "Kiểm tra hình vẽ. Vị trí phải nằm trong khu vực đơn và cách đối tượng tối đa 10 m.");
            coverage.put(UUID.fromString(rs.getString(1)),status);
          },JSON.valueToTree(body.area().coverageArea()).toString(),JSON.valueToTree(shapes).toString(),
          JSON.valueToTree(geometries).toString());
    }
    return coverage;
  }

  public static void checkLinks(List<Poi> pois, ChecklistPreview.Result result, Set<String> warnings) {
    for (var p:pois) for (var l:p.links()) if (l.code()!=null)
      require(result.tasks().stream().anyMatch(t->t.code().equals(l.code()) &&
          t.sources().stream().anyMatch(s->s.applicationId().equals(l.applicationId()))));
    for (var t:result.tasks()) {
      var targets=new HashSet<UUID>();
      for (var s:t.sources()) if (s.selected())
        bindings(pois,s.applicationId(),t.code()).forEach(b->targets.add(b.id()));
      limit(targets.size(),LIMITS.pointsPerItem(),warnings);
    }
  }

  private static void limit(int count, ChecklistContract.Threshold threshold, Set<String> warnings) {
    if (count>threshold.max()) throw new ApiException(ErrorCode.INVALID_REQUEST,"Vượt giới hạn vị trí hoặc số đỉnh.");
    if (count>=threshold.warning()) warnings.add("POI_COUNT_WARNING");
  }
}
