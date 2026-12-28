package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalog;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.util.GeoReader;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.geom.util.PolygonExtracter;
import org.locationtech.jts.operation.overlayng.*;
import org.locationtech.jts.operation.union.UnaryUnionOp;

public final class DraftGeometry {
  private DraftGeometry() {}

  public record Origin(
      String typeCode,
      Map<String, Object> geometry,
      UUID splitFrom,
      String osmKey,
      java.time.Instant fetchedAt,
      boolean converted) {
    public boolean osm() {
      return osmKey != null && !converted;
    }
  }

  public record Zone(
      UUID id,
      String status,
      double objectRatio,
      double areaRatio,
      double areaM2,
      boolean suggested,
      List<Map<String, Object>> pieces,
      Origin origin,
      String source) {}

  public record Pair(
      UUID a,
      UUID b,
      String relation,
      String decision,
      double iou,
      double onA,
      double onB,
      String signature,
      Map<String, Object> overlap) {}

  public record Report(List<Zone> zones, List<Pair> pairs, List<Map<String, Object>> split) {}

  static void require(boolean ok, String msg) {
    if (!ok) throw new ApiException(ErrorCode.INVALID_REQUEST, msg);
  }

  static Geometry parse(Map<String, Object> json) {
    if (json == null || !"MultiPolygon".equals(json.get("type")))
      return MonitoringAreaService.parse(json);
    require(json.get("coordinates") instanceof List<?>, "Thiếu tọa độ.");
    var coordinates = (List<?>) json.get("coordinates");
    require(!coordinates.isEmpty() && coordinates.size() <= 10, "Chỉ cho phép từ 1 đến 10 mảnh.");
    var parts = new Polygon[coordinates.size()];
    for (int i = 0; i < parts.length; i++) {
      require(coordinates.get(i) instanceof List<?>, "Mảnh không hợp lệ.");
      parts[i] =
          MonitoringAreaService.parse(Map.of("type", "Polygon", "coordinates", coordinates.get(i)));
    }
    var result = parts[0].getFactory().createMultiPolygon(parts);
    require(result.isValid(), "Các mảnh không được chồng lấn hoặc có chung cạnh.");
    return result;
  }

  static int vertices(Geometry g) {
    int n = 0, holes = 0;
    for (int i = 0; i < g.getNumGeometries(); i++) {
      var p = (Polygon) g.getGeometryN(i);
      holes += p.getNumInteriorRing();
      n += p.getNumPoints() - 1 - p.getNumInteriorRing();
    }
    require(holes <= 20, "Tối đa 20 lỗ trên mỗi đối tượng.");
    return n;
  }

  @SuppressWarnings("unchecked")
  static List<Map<String, Object>> pieces(Geometry g) {
    List<Polygon> ps = PolygonExtracter.getPolygons(g);
    return ps.stream().filter(p -> !p.isEmpty()).map(GeoReader::toCoverageArea).toList();
  }

  static Map<String, Object> json(Geometry g) {
    var parts = pieces(g);
    if (parts.isEmpty()) return null;
    return parts.size() == 1
        ? parts.getFirst()
        : Map.of(
            "type",
            "MultiPolygon",
            "coordinates",
            parts.stream().map(p -> p.get("coordinates")).toList());
  }

  static Geometry intersection(Geometry a, Geometry b) {
    if (!a.getEnvelopeInternal().intersects(b.getEnvelopeInternal()))
      return a.getFactory().createPolygon();
    return OverlayNGRobust.overlay(a, b, OverlayNG.INTERSECTION);
  }

  // Spherical areas for ratios. Absolute minimum area is enforced separately by PostGIS.
  private static double ring(LineString line) {
    double sum = 0, base = Math.sin(Math.toRadians(line.getCoordinateN(0).y));
    for (int i = 1; i < line.getNumPoints(); i++) {
      var a = line.getCoordinateN(i - 1);
      var b = line.getCoordinateN(i);
      sum +=
          Math.toRadians(b.x - a.x)
              * ((Math.sin(Math.toRadians(a.y)) - base) + (Math.sin(Math.toRadians(b.y)) - base));
    }
    return Math.abs(sum) * 6371008.8 * 6371008.8 / 2;
  }

  static double size(Geometry g) {
    if (g instanceof Polygon p) {
      if (p.isEmpty()) return 0;
      double a = ring(p.getExteriorRing());
      for (int i = 0; i < p.getNumInteriorRing(); i++) a -= ring(p.getInteriorRingN(i));
      return a;
    }
    if (!(g instanceof GeometryCollection)) return 0;
    double total = 0;
    for (int i = 0; i < g.getNumGeometries(); i++) total += size(g.getGeometryN(i));
    return total;
  }

  static List<Map<String, Object>> split(Geometry g, String axis, int percent) {
    if ("PARTS".equals(axis)) {
      require(g.getNumGeometries() > 1, "Đối tượng chỉ có một mảnh.");
      return pieces(g);
    }
    require(
        ("X".equals(axis) || "Y".equals(axis)) && percent >= 1 && percent <= 99,
        "Chọn trục và tỷ lệ tách hợp lệ.");
    var e = g.getEnvelopeInternal();
    boolean x = "X".equals(axis);
    double dx = e.getMinX() + e.getWidth() * percent / 100,
        dy = e.getMinY() + e.getHeight() * percent / 100;
    var first =
        g.getFactory()
            .toGeometry(
                new Envelope(e.getMinX(), x ? dx : e.getMaxX(), e.getMinY(), x ? e.getMaxY() : dy));
    var second =
        g.getFactory()
            .toGeometry(
                new Envelope(x ? dx : e.getMinX(), e.getMaxX(), x ? e.getMinY() : dy, e.getMaxY()));
    var parts = new ArrayList<>(pieces(intersection(g, first)));
    parts.addAll(pieces(intersection(g, second)));
    require(parts.size() > 1, "Không thể tách theo đường này.");
    return parts;
  }

  static void lineage(Body previous, Body next, Map<UUID, Origin> origins) {
    var old = new HashMap<UUID, Item>();
    if (previous != null) for (var i : previous.objects()) old.put(i.id(), i);
    var children = new HashMap<UUID, List<Geometry>>();
    for (var i : next.objects()) {
      var origin = origins.get(i.id());
      if (origin != null)
        require(
            old.containsKey(i.id())
                && i.geometry() != null
                && Objects.equals(origin.splitFrom(), i.splitFrom()),
            "Không thể thay đổi nguồn đối tượng.");
      else if (i.splitFrom() != null) {
        require(
            i.geometry() != null
                && !old.containsKey(i.id())
                && old.containsKey(i.splitFrom())
                && old.get(i.splitFrom()).geometry() != null,
            "Nguồn tách không hợp lệ.");
        children.computeIfAbsent(i.splitFrom(), k -> new ArrayList<>()).add(parse(i.geometry()));
      }
    }
    children.forEach(
        (id, parts) -> {
          require(
              parts.size() > 1 && next.objects().stream().noneMatch(i -> id.equals(i.id())),
              "Tách phải thay hình gốc bằng các mã mới.");
          var original = parse(old.get(id).geometry());
          var union = UnaryUnionOp.union(parts);
          double sum = parts.stream().mapToDouble(Geometry::getArea).sum();
          double tolerance = original.getArea() * 1e-8;
          require(
              sum - union.getArea() <= tolerance
                  && OverlayNGRobust.overlay(original, union, OverlayNG.SYMDIFFERENCE).getArea()
                      <= tolerance,
              "Các phần tách phải bảo toàn hình gốc và không chồng lấn.");
        });
  }

  static String digest(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String key(Item i, Geometry g) {
    return i.id()
        + ":"
        + i.typeCode()
        + ":"
        + i.parentId()
        + ":"
        + i.aggregate()
        + ":"
        + digest(g.norm().toText());
  }

  // Compensate for binary subtraction at WGS84 longitudes, never compare display percentages.
  static boolean reaches(double ratio, int percent) {
    return ratio * 100 + 1e-9 >= percent;
  }

  static Pair relate(Item a, Item b, Geometry ga, Geometry gb, ObjectCatalog config) {
    if (!ga.getEnvelopeInternal().intersects(gb.getEnvelopeInternal()))
      return new Pair(a.id(), b.id(), "DISJOINT", "ALLOW", 0, 0, 0, null, null);
    var common = intersection(ga, gb);
    double i = size(common);
    if (i <= 0)
      return new Pair(
          a.id(), b.id(), common.isEmpty() ? "DISJOINT" : "TOUCHES", "ALLOW", 0, 0, 0, null, null);
    double aa = size(ga), bb = size(gb);
    double iou = Math.min(1, i / (aa + bb - i)),
        onA = Math.min(1, i / aa),
        onB = Math.min(1, i / bb);
    var limits = config.settings();
    boolean equal = ga.equalsTopo(gb),
        aCovers = ga.covers(gb),
        bCovers = gb.covers(ga),
        same = a.typeCode().equals(b.typeCode());
    String relation =
        equal
            ? "EQUALS"
            : reaches(iou, limits.duplicate())
                ? "NEAR_DUPLICATE"
                : aCovers || bCovers ? "CONTAINS" : "OVERLAPS";
    var parent = bCovers && !equal ? b : a;
    var child = parent == a ? b : a;
    var rule =
        config.relations().stream()
            .filter(
                r ->
                    r.parentCode().equals(parent.typeCode())
                            && r.childCode().equals(child.typeCode())
                        || (equal || (!aCovers && !bCovers))
                            && r.parentCode().equals(child.typeCode())
                            && r.childCode().equals(parent.typeCode()))
            .map(Relation::decision)
            .max(Comparator.naturalOrder())
            .orElse(null);
    boolean deny =
        equal && same
            || aCovers && a.aggregate()
            || bCovers && b.aggregate()
            || rule == Decision.DENY;
    boolean confirm = equal || rule == Decision.CONFIRM || same && reaches(iou, limits.confirm());
    String decision =
        deny
            ? "DENY"
            : confirm
                ? "CONFIRM"
                : rule == Decision.ALLOW
                    ? "ALLOW"
                    : reaches(iou, limits.notice()) ? "NOTICE" : "ALLOW";
    String signature =
        digest(
            key(a, ga)
                + "|"
                + key(b, gb)
                + "|"
                + limits.notice()
                + ":"
                + limits.confirm()
                + ":"
                + limits.duplicate()
                + ":"
                + rule);
    return new Pair(a.id(), b.id(), relation, decision, iou, onA, onB, signature, json(common));
  }

  static String source(Origin o, Geometry g) {
    if (o == null || !o.osm()) return "MANUAL";
    return o.splitFrom() == null && parse(o.geometry()).equalsTopo(g) ? "OSM" : "OSM_EDITED";
  }

  static Report inspect(
      Body body,
      ObjectCatalog config,
      Map<UUID, Origin> origins,
      UUID splitId,
      String axis,
      int percent) {
    var boundary = MonitoringAreaService.parse(body.area().coverageArea());
    var items =
        body.objects().stream()
            .filter(i -> i.geometry() != null)
            .sorted(Comparator.comparing(Item::id))
            .toList();
    var zones = new ArrayList<Zone>();
    var pairs = new ArrayList<Pair>();
    var geometries = new LinkedHashMap<UUID, Geometry>();
    var parents = new HashMap<UUID, UUID>();
    var limits = config.settings();
    List<Map<String, Object>> parts = List.of();
    for (var item : items) {
      var g = parse(item.geometry());
      geometries.put(item.id(), g);
      if (item.parentId() != null) parents.put(item.id(), item.parentId());
      var inside = boundary.covers(g);
      var cut = inside ? g : intersection(g, boundary);
      double area = size(g),
          intersection = size(cut),
          portion = inside ? 1 : Math.min(1, intersection / area),
          coverage = Math.min(1, intersection / size(boundary));
      var status =
          inside
              ? "INSIDE"
              : intersection <= 0
                  ? "OUTSIDE"
                  : reaches(portion, limits.almost())
                      ? "ALMOST"
                      : reaches(portion, limits.partial()) ? "PARTIAL" : "MINOR";
      var type =
          config.types().stream()
              .filter(t -> t.code().equals(item.typeCode()))
              .findFirst()
              .orElseThrow();
      boolean suggested =
          intersection > 0
              && intersection >= type.minAreaM2().doubleValue()
              && (reaches(portion, limits.partial()) || reaches(coverage, limits.coverage()));
      zones.add(
          new Zone(
              item.id(),
              status,
              portion,
              coverage,
              area,
              suggested,
              inside ? List.of() : pieces(cut),
              origins.get(item.id()),
              source(origins.get(item.id()), g)));
      if (item.id().equals(splitId)) {
        parts = split(g, axis, percent);
        require(
            parts.size() + items.size() - 1 <= limits.objectLimit(),
            "Tách vượt hạn mức đối tượng.");
        for (var part : parts) {
          var piece = parse(part);
          var origin = origins.get(item.id());
          require(
              vertices(piece) <= (origin != null && origin.osm() ? 500 : 100),
              "Phần tách vượt giới hạn đỉnh.");
          require(size(piece) >= limits.manualMin(), "Có phần tách quá nhỏ.");
        }
      }
    }
    require(splitId == null || !parts.isEmpty(), "Không tìm thấy hình cần tách.");
    parents.forEach(
        (id, parent) -> {
          require(
              geometries.containsKey(parent) && geometries.get(parent).covers(geometries.get(id)),
              "Đối tượng cha phải bao phủ đối tượng con.");
          var seen = new HashSet<UUID>();
          for (UUID cur = id; cur != null; cur = parents.get(cur))
            require(seen.add(cur), "Không cho phép vòng lặp cha con.");
        });
    for (int i = 0; i < items.size(); i++)
      for (int j = i + 1; j < items.size(); j++) {
        var a = items.get(i);
        var b = items.get(j);
        pairs.add(relate(a, b, geometries.get(a.id()), geometries.get(b.id()), config));
      }
    return new Report(zones, pairs, parts);
  }
}
