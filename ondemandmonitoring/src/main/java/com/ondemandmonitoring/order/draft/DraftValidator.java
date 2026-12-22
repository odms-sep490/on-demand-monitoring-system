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
      require(
          !ready || !"OTHER".equals(item.typeCode()) || !item.description().isBlank(),
          "Hãy nhập mô tả cho loại Khác.");
      var remaining = new HashSet<>(item.answers().keySet());
      for (var binding : type.fields()) {
        var field = fields.get(binding.fieldCode());
        remaining.remove(field.code());
        var answer = item.answers().get(field.code());
        if (answer == null)
          require(
              !ready || !binding.required(),
              "Cần trả lời hoặc chọn Không rõ cho " + field.nameVi());
        else require(valid(field, answer), "Câu trả lời không hợp lệ cho " + field.nameVi());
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

  static boolean valid(Field f, Answer answer) {
    Object v = answer.value();
    if (answer.unknown()) return v == null;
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
        yield (f.kind() != Kind.INTEGER || x.stripTrailingZeros().scale() <= 0)
            && (f.minimum() == null || x.compareTo(f.minimum()) >= 0)
            && (f.maximum() == null || x.compareTo(f.maximum()) <= 0);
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
