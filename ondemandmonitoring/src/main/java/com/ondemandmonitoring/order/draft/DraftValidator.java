package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class DraftValidator {
  private final MonitoringAreaService areas;
  private final OrderDraftRepository drafts;

  private static void require(boolean ok, String message) {
    if (!ok) throw new ApiException(ErrorCode.INVALID_REQUEST, message);
  }

  static void schema(Body body) {
    if (!body.v2()) {
      require((body.schemaVersion() == null || body.schemaVersion() == 1)
              && (body.step() == Step.OBJECTS || body.step() == Step.READY)
              && body.serviceConfigVersion() == null && body.serviceApplications() == null
              && body.customServiceRequests() == null && body.pairReasons() == null,
          "Phiên bản bản nháp không hợp lệ.");
      return;
    }
    require(body.serviceConfigVersion() != null && body.serviceConfigVersion() > 0
            && body.serviceApplications() != null && body.customServiceRequests() != null
            && body.pairReasons() != null, "Thiếu thông tin dịch vụ của nháp V2.");
  }

  void validate(Body body, Selection catalog, Map<UUID, DraftGeometry.Origin> sources) {
    var area = body.area();
    require(
        area.coverageAreaShape() != Shape.WHOLE_AREA && Double.isFinite(area.radiusM()),
        "Khu vực không hợp lệ.");
    Polygon boundary = MonitoringAreaService.parse(area.coverageArea());
    if (area.coverageAreaShape() == Shape.RECTANGLE)
      require(boundary.isRectangle(), "Khu vực không phải hình chữ nhật.");
    if (area.coverageAreaShape() == Shape.CIRCLE) {
      var center = area.coverageAreaCenter();
      require(
          center != null && area.radiusM() > 0 && circle(boundary, center, area.radiusM()),
          "Tâm hoặc bán kính không khớp hình tròn.");
    }
    areas.checkRegion(boundary).warning();
    var items = body.objects();
    boolean ready = body.step() != Step.OBJECTS;
    require(!ready || !items.isEmpty(), "Chọn ít nhất một đối tượng.");
    require(items.size() <= catalog.settings().objectLimit(), "Vượt giới hạn đối tượng hiện tại.");
    var ids = new HashSet<UUID>();
    var fields = catalog.fields().stream().collect(Collectors.toMap(Field::code, f -> f));
    var drawings = new ArrayList<String>();
    int total = 0;
    for (var item : items) {
      require(ids.add(item.id()), "Trùng mã đối tượng.");
      var type =
          catalog.types().stream()
              .filter(t -> t.code().equals(item.typeCode()))
              .findFirst()
              .orElseThrow(
                  () ->
                      new ApiException(
                          ErrorCode.INVALID_REQUEST, "Loại đối tượng không còn hoạt động."));
      if ("WHOLE_AREA".equals(type.code())) {
        require(
            items.size() == 1
                && item.shape() == Shape.WHOLE_AREA
                && item.geometry() == null
                && item.parentId() == null
                && item.splitFrom() == null
                && !item.aggregate(),
            "Toàn khu vực phải đứng riêng và dùng đúng biên khu vực.");
        total += boundary.getNumPoints() - 1 - boundary.getNumInteriorRing();
      } else {
        var origin = sources.get(item.id());
        boolean osm = origin != null && origin.osm();
        require(
            (type.allowManual() || osm) && item.shape() != Shape.WHOLE_AREA,
            "Loại này không cho phép tự vẽ.");
        int max = 100;
        if (osm) {
          var original = DraftGeometry.parse(origin.geometry());
          var edited = DraftGeometry.parse(item.geometry());
          boolean unchanged = original.equalsTopo(edited);
          max = unchanged ? 1000 : 500;
          if (!unchanged && original.getNumPoints() == edited.getNumPoints()) {
            var a = original.getEnvelopeInternal();
            var b = edited.getEnvelopeInternal();
            double dx = b.getMinX() - a.getMinX(), dy = b.getMinY() - a.getMinY();
            var moved =
                org.locationtech.jts.geom.util.AffineTransformation.translationInstance(dx, dy)
                    .transform(original);
            require(
                !moved.norm().equalsExact(edited.norm(), 1e-10),
                "Không được di chuyển toàn bộ hình OSM. Hãy chuyển sang tự vẽ.");
          }
          require(
              DraftGeometry.intersection(original, edited).getArea() > 0,
              "Hình mới không giao hình OSM. Hãy xác nhận chuyển sang tự vẽ.");
        }
        total += validateDrawing(item, drawings, max);
      }
      require(total <= 5000, "Tổng số đỉnh vượt 5.000.");
      require(!ready || !item.name().isBlank(), "Hãy nhập tên đối tượng.");
      require(!ready || !item.description().isBlank(), "Hãy nhập mô tả đối tượng.");
      var remaining = new HashSet<>(item.answers().keySet());
      for (var binding : type.fields()) {
        var field = fields.get(binding.fieldCode());
        remaining.remove(field.code());
        var answer = item.answers().get(field.code());
        boolean required = binding.required() || isHeightField(field);
        if (answer == null) {
          require(
              !ready || !required,
              isHeightField(field)
                  ? "Vui lòng nhập " + field.nameVi() + " để phục vụ xin phép bay."
                  : "Cần trả lời hoặc chọn Không rõ cho " + field.nameVi());
        } else {
          validateAnswer(field, answer);
        }
      }
      require(remaining.isEmpty(), "Có trường không còn thuộc loại đối tượng này.");
    }
    int minimum = catalog.settings().manualMin();
    require(
        drafts.allMeetMinimum(drawings, minimum),
        "Diện tích tự vẽ tối thiểu là " + minimum + " m².");
  }

  private int validateDrawing(Item item, List<String> drawings, int max) {
    var draw = DraftGeometry.parse(item.geometry());
    int count = DraftGeometry.vertices(draw);
    require(
        switch (item.shape()) {
          case POLYGON -> count <= max;
          case CIRCLE -> draw instanceof Polygon p && circle(p, null, 0);
          case RECTANGLE -> count == 4 && draw.isRectangle();
          default -> false;
        },
        "Hình vẽ không đúng dạng hoặc vượt giới hạn đỉnh.");

    drawings.add(draw.toText());
    return count;
  }

  // The map samples 64 bearings from north, counterclockwise, on a sphere.
  private static boolean circle(Polygon polygon, List<Double> center, double radius) {
    if (polygon.getNumInteriorRing() != 0 || polygon.getNumPoints() != 65) return false;
    var points = polygon.getExteriorRing();
    var north = points.getCoordinateN(0);
    var south = points.getCoordinateN(32);
    double lon = center == null ? north.x : center.getFirst();
    double lat = Math.toRadians(center == null ? (north.y + south.y) / 2 : center.getLast());
    double distance = center == null ? Math.toRadians(north.y - south.y) / 2 : radius / 6371008.8;
    if (!Double.isFinite(distance)
        || distance <= 0
        || !Double.isFinite(lon)
        || !Double.isFinite(lat)) return false;
    for (int i = 0; i < 64; i++) {
      double bearing = -Math.PI * i / 32;
      double y =
          Math.asin(
              Math.sin(lat) * Math.cos(distance)
                  + Math.cos(lat) * Math.sin(distance) * Math.cos(bearing));
      double x =
          lon
              + Math.toDegrees(
                  Math.atan2(
                      Math.sin(bearing) * Math.sin(distance) * Math.cos(lat),
                      Math.cos(distance) - Math.sin(lat) * Math.sin(y)));
      var point = points.getCoordinateN(i);
      if (!(Math.abs(point.x - x) < 1e-8 && Math.abs(point.y - Math.toDegrees(y)) < 1e-8))
        return false;
    }
    return true;
  }

  private static boolean isHeightField(Field field) {
    return "HEIGHT".equals(field.code()) || "TREE_HEIGHT".equals(field.code());
  }

  private static BigDecimal effectiveMinimum(Field f) {
    if (f.minimum() != null) return f.minimum();
    return isHeightField(f) ? BigDecimal.ZERO : null;
  }

  private static BigDecimal effectiveMaximum(Field f) {
    if (isHeightField(f)) {
      BigDecimal cap = BigDecimal.valueOf(120);
      return f.maximum() != null && f.maximum().compareTo(cap) < 0 ? f.maximum() : cap;
    }
    return f.maximum();
  }

  private static String unitSuffix(Field f) {
    return f.unit() != null && !f.unit().isBlank() ? " " + f.unit() : "";
  }

  private static void validateAnswer(Field f, Answer answer) {
    Object v = answer.value();
    if (answer.unknown()) {
      require(
          !isHeightField(f),
          f.nameVi() + " là thông tin bắt buộc để phục vụ xin phép bay, không thể chọn Không rõ.");
      require(v == null, "Câu trả lời không hợp lệ cho " + f.nameVi());
      return;
    }
    if (f.kind() == Kind.INTEGER || f.kind() == Kind.DECIMAL) {
      require(
          v instanceof Number n && Double.isFinite(n.doubleValue()),
          "Câu trả lời không hợp lệ cho " + f.nameVi());
      var x = new BigDecimal(((Number) v).toString());
      require(
          f.kind() != Kind.INTEGER || x.stripTrailingZeros().scale() <= 0,
          "Câu trả lời không hợp lệ cho " + f.nameVi());
      var min = effectiveMinimum(f);
      var max = effectiveMaximum(f);
      if (min != null && x.compareTo(min) < 0) {
        throw new ApiException(
            ErrorCode.INVALID_REQUEST,
            f.nameVi() + " phải từ " + min.stripTrailingZeros().toPlainString() + unitSuffix(f) + " trở lên.");
      }
      if (max != null && x.compareTo(max) > 0) {
        throw new ApiException(
            ErrorCode.INVALID_REQUEST,
            f.nameVi()
                + " vượt quá giới hạn tối đa ("
                + max.stripTrailingZeros().toPlainString()
                + unitSuffix(f)
                + ").");
      }
      return;
    }
    require(valid(f, answer), "Câu trả lời không hợp lệ cho " + f.nameVi());
  }

  static boolean valid(Field f, Answer answer) {
    Object v = answer.value();
    if (answer.unknown()) return !isHeightField(f) && v == null;
    return switch (f.kind()) {
      case TEXT, LONG_TEXT ->
          v instanceof String s
              && !s.isBlank()
              && s.length() <= (f.kind() == Kind.TEXT ? 255 : 1000);
      case DATE -> {
        try {
          yield v instanceof String s && s.length() == 10 && LocalDate.parse(s).getYear() > 0;
        } catch (DateTimeException e) {
          yield false;
        }
      }
      case INTEGER, DECIMAL -> {
        if (!(v instanceof Number n) || !Double.isFinite(n.doubleValue())) yield false;
        var x = new BigDecimal(n.toString());
        var min = effectiveMinimum(f);
        var max = effectiveMaximum(f);
        yield (f.kind() != Kind.INTEGER || x.stripTrailingZeros().scale() <= 0)
            && (min == null || x.compareTo(min) >= 0)
            && (max == null || x.compareTo(max) <= 0);
      }
      case BOOLEAN -> v instanceof Boolean;
      case SINGLE -> f.options().stream().anyMatch(o -> o.code().equals(v));
      case MULTIPLE ->
          v instanceof List<?> xs
              && !xs.isEmpty()
              && xs.size() <= f.options().size()
              && new HashSet<>(xs).size() == xs.size()
              && xs.stream().allMatch(x -> f.options().stream().anyMatch(o -> o.code().equals(x)));
    };
  }
}
