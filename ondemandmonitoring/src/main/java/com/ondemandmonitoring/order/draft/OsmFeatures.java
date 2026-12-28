package com.ondemandmonitoring.order.draft;

import com.fasterxml.jackson.databind.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalog;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.order.draft.OrderDraft.Answer;
import java.util.*;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.operation.linemerge.LineMerger;
import org.locationtech.jts.operation.union.UnaryUnionOp;

final class OsmFeatures {
  static final ObjectMapper JSON = new ObjectMapper();
  static final GeometryFactory GF = new GeometryFactory(new PrecisionModel(), 4326);
  static final Set<String> KEYS =
      Set.of(
          "building",
          "building:levels",
          "building:part",
          "landuse",
          "leisure",
          "amenity",
          "natural",
          "man_made",
          "name",
          "name:vi",
          "name:en",
          "height",
          "sport",
          "surface",
          "indoor",
          "area",
          "boundary",
          "type",
          "construction");

  record Feature(String key, Map<String, String> tags, Map<String, Object> geometry) {}

  record Data(List<Feature> features, boolean complete) {}

  record Suggestion(
      String key,
      String typeCode,
      String name,
      Map<String, Object> geometry,
      double areaM2,
      double portion,
      double coverage,
      String status,
      Map<String, Answer> answers,
      Map<String, Object> insideGeometry) {}

  static boolean matches(Map<String, String> t, Rule r) {
    String land = t.getOrDefault("landuse", ""),
        leisure = t.getOrDefault("leisure", ""),
        natural = t.getOrDefault("natural", "");
    return switch (r) {
      case BUILDING ->
          (t.containsKey("building") && !"no".equals(t.get("building")))
              || (t.containsKey("building:part") && !"no".equals(t.get("building:part")));
      case CONSTRUCTION -> land.equals("construction") || "construction".equals(t.get("building"));
      case INDUSTRIAL -> land.equals("industrial");
      case SPORTS -> Set.of("pitch", "stadium", "sports_centre", "track").contains(leisure);
      case PARKING -> "parking".equals(t.get("amenity"));
      case GREEN_SPACE ->
          Set.of("park", "garden", "recreation_ground").contains(leisure)
              || Set.of("grass", "recreation_ground", "village_green").contains(land);
      case FOREST -> land.equals("forest") || natural.equals("wood");
      case AGRICULTURE ->
          Set.of("farmland", "orchard", "vineyard", "plant_nursery", "farmyard").contains(land);
      case WATER -> natural.equals("water") || Set.of("basin", "reservoir").contains(land);
      case LAND -> Set.of("brownfield", "greenfield", "meadow").contains(land);
      case INFRASTRUCTURE -> "bridge".equals(t.get("man_made"));
    };
  }

  private static LineString line(JsonNode points) {
    var coords = new ArrayList<Coordinate>();
    if (!points.isArray() || points.size() > 2000) throw new IllegalArgumentException();
    for (var p : points) {
      double x = p.path("lon").asDouble(Double.NaN), y = p.path("lat").asDouble(Double.NaN);
      if (!(Math.abs(x) <= 180 && Math.abs(y) <= 90)) throw new IllegalArgumentException();
      coords.add(new Coordinate(x, y));
    }
    if (coords.size() < 2) throw new IllegalArgumentException();
    return GF.createLineString(coords.toArray(Coordinate[]::new));
  }

  static Geometry rings(LineMerger merger) {
    var polygons = new ArrayList<Polygon>();
    for (Object obj : merger.getMergedLineStrings()) {
      var l = (LineString) obj;
      if (!l.isRing()) throw new IllegalArgumentException();
      var p = GF.createPolygon(l.getCoordinates());
      if (!p.isValid()) throw new IllegalArgumentException();
      polygons.add(p);
    }
    return polygons.isEmpty() ? GF.createPolygon() : UnaryUnionOp.union(polygons);
  }

  static Geometry relation(JsonNode node, Set<Long> refs) {
    var outer = new LineMerger();
    var inner = new LineMerger();
    int points = 0;
    for (var m : node.path("members")) {
      String role = m.path("role").asText();
      if (!Set.of("outer", "inner", "").contains(role)) continue;
      if (!"way".equals(m.path("type").asText())) throw new IllegalArgumentException();
      points += m.path("geometry").size();
      if (points > 3000) throw new IllegalArgumentException();
      ("inner".equals(role) ? inner : outer).add(line(m.path("geometry")));
      refs.add(m.path("ref").asLong());
    }
    var shell = rings(outer);
    var holes = rings(inner);
    if (shell.isEmpty() || !holes.isEmpty() && !shell.covers(holes))
      throw new IllegalArgumentException();
    return holes.isEmpty() ? shell : shell.difference(holes);
  }

  static Data parse(byte[] bytes) throws java.io.IOException {
    var root = JSON.readTree(bytes);
    if (root == null || root.has("remark") || !root.path("elements").isArray())
      throw new java.io.IOException("Invalid Overpass response");
    var found = new LinkedHashMap<String, Feature>();
    var members = new HashSet<Long>();
    boolean complete = true;
    int n = 0;
    for (var el : root.path("elements")) {
      String kind = el.path("type").asText();
      long id = el.path("id").asLong();
      if ("node".equals(kind)) continue;
      if (id <= 0 || !Set.of("way", "relation").contains(kind)) {
        complete = false;
        continue;
      }
      if (++n > 2000) {
        complete = false;
        break;
      }
      var tags = new HashMap<String, String>();
      for (String k : KEYS) {
        String v = el.path("tags").path(k).asText("").trim();
        if (!v.isEmpty() && v.length() <= 256) tags.put(k, v);
      }
      if (tags.containsKey("boundary")
          || "no".equals(tags.get("area"))
          || tags.containsKey("indoor") && !"no".equals(tags.get("indoor"))
          || Arrays.stream(Rule.values()).noneMatch(r -> matches(tags, r))) continue;
      try {
        var refs = new HashSet<Long>();
        Geometry g;
        if (kind.equals("relation")) {
          if (!"multipolygon".equals(tags.get("type"))) continue;
          g = relation(el, refs);
        } else {
          var l = line(el.path("geometry"));
          if (!l.isClosed()) continue;
          g = GF.createPolygon(l.getCoordinates());
        }
        if (!g.isValid()
            || g.isEmpty()
            || g.getNumGeometries() > 10
            || DraftGeometry.vertices(g) > 1000) {
          complete = false;
          continue;
        }
        String key = kind + "/" + id;
        found.putIfAbsent(key, new Feature(key, tags, DraftGeometry.json(g)));
        members.addAll(refs);
      } catch (RuntimeException ex) {
        complete = false;
      }
    }
    members.forEach(id -> found.remove("way/" + id));
    if (!complete && found.isEmpty()) throw new java.io.IOException("Incomplete Overpass data");
    return new Data(List.copyOf(found.values()), complete);
  }

  private static Map<String, Answer> hints(Feature f, ObjectType type, Map<String, Field> fields) {
    var answers = new HashMap<String, Answer>();
    var t = f.tags();
    for (var b : type.fields()) {
      var field = fields.get(b.fieldCode());
      if (field == null) continue;
      String code = field.code();
      Object v =
          switch (code) {
            case "FLOORS" ->
                t.getOrDefault("building:levels", "").matches("[0-9]{1,4}")
                    ? Integer.valueOf(t.get("building:levels"))
                    : null;
            case "HEIGHT" ->
                "m".equals(field.unit())
                        && t.getOrDefault("height", "").matches("[0-9]{1,5}([.][0-9]+)?[ ]?m?")
                    ? Double.valueOf(t.get("height").replace("m", "").trim())
                    : null;
            case "SPORT" ->
                Map.of("soccer", "Football", "tennis", "Tennis", "basketball", "Basketball")
                    .get(t.getOrDefault("sport", ""));
            case "SURFACE" ->
                Map.of(
                        "grass",
                        "Grass",
                        "artificial_turf",
                        "Artificial turf",
                        "concrete",
                        "Concrete")
                    .get(t.getOrDefault("surface", ""));
            default -> null;
          };
      if (v instanceof String label)
        v =
            field.options().stream()
                .filter(o -> o.nameEn().equalsIgnoreCase(label))
                .map(Option::code)
                .findFirst()
                .orElse(null);
      if (v != null && DraftValidator.valid(field, new Answer(false, v)))
        answers.put(code, new Answer(false, v));
    }
    return answers;
  }

  static List<Suggestion> filter(
      Data data, Polygon boundary, ObjectCatalog config, boolean customerSearch) {
    var types = new HashMap<String, ObjectType>();
    config.types().stream().filter(ObjectType::active).forEach(t -> types.put(t.code(), t));
    var fields = new HashMap<String, Field>();
    config.fields().stream().filter(Field::active).forEach(t -> fields.put(t.code(), t));
    var rules =
        config.mappings().stream()
            .filter(
                m ->
                    m.active()
                        && types.containsKey(m.typeCode())
                        && !Set.of("OTHER", "WHOLE_AREA").contains(m.typeCode()))
            .sorted(Comparator.comparing(Mapping::priority))
            .toList();
    var limits = config.settings();
    double total = DraftGeometry.size(boundary);
    var result = new ArrayList<Suggestion>();
    var buildings = new ArrayList<Geometry>();
    var parts = new ArrayList<Suggestion>();
    for (var f : data.features()) {
      var rule =
          rules.stream().filter(r -> matches(f.tags(), r.ruleCode())).findFirst().orElse(null);
      if (rule == null) continue;
      var type = types.get(rule.typeCode());
      var g = DraftGeometry.parse(f.geometry());
      if (!boundary.getEnvelopeInternal().intersects(g.getEnvelopeInternal())) continue;
      var inside = boundary.covers(g);
      var common = inside ? g : DraftGeometry.intersection(boundary, g);
      double size = DraftGeometry.size(g), cut = DraftGeometry.size(common);
      if (cut <= 0 || cut < type.minAreaM2().doubleValue()) continue;
      double portion = Math.min(1, cut / size), coverage = Math.min(1, cut / total);
      String status =
          inside
              ? "INSIDE"
              : DraftGeometry.reaches(portion, limits.almost())
                  ? "ALMOST"
                  : DraftGeometry.reaches(portion, limits.partial()) ? "PARTIAL" : "MINOR";
      // Exclude surrounding features before building-part deduplication and the result cap.
      if (customerSearch && "MINOR".equals(status)) continue;
      String name =
          f.tags()
              .getOrDefault(
                  "name:vi", f.tags().getOrDefault("name", f.tags().getOrDefault("name:en", "")));
      var s =
          new Suggestion(
              f.key(),
              type.code(),
              name.substring(0, Math.min(150, name.length())),
              f.geometry(),
              size,
              portion,
              coverage,
              status,
              hints(f, type, fields),
              inside ? null : DraftGeometry.json(common));
      if (f.tags().containsKey("building:part")) parts.add(s);
      else {
        result.add(s);
        if (f.tags().containsKey("building")) buildings.add(g);
      }
    }
    for (var p : parts) {
      var shape = DraftGeometry.parse(p.geometry());
      if (buildings.stream().noneMatch(b -> b.covers(shape))) result.add(p);
    }
    result.sort(
        Comparator.comparing((Suggestion s) -> hidden(s, limits))
            .thenComparing(s -> !s.status().equals("INSIDE"))
            .thenComparing(s -> s.name().isBlank())
            .thenComparing(Comparator.comparingDouble(Suggestion::areaM2).reversed())
            .thenComparing(Suggestion::key));
    return result;
  }

  static boolean hidden(Suggestion s, Limits limits) {
    return s.status().equals("MINOR") && !DraftGeometry.reaches(s.coverage(), limits.coverage());
  }
}
