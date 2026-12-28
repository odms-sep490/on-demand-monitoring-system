package com.ondemandmonitoring.order.service;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.flightarea.client.MinistryFlightBanClient;
import com.ondemandmonitoring.order.util.GeoReader;
import com.ondemandmonitoring.review.domain.ReviewRegionPolicy;
import com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class MonitoringAreaService {
    private final ReviewRegionPolicyRepository regions;
    private final MinistryFlightBanClient flightBan;

    public record Position(double latitude, double longitude) {}
    public record Result(String status, Double areaM2, String operatingAreaName, Position representativePoint,
                         List<String> warnings, List<String> errors, List<Map<String,Object>> outside) {
        static Result blocked(String reason, List<Map<String,Object>> outside) {
            return new Result("BLOCKED", null, null, null, List.of(), List.of(reason), outside);
        }

        public String warning() {
            if (!errors.isEmpty()) throw new ApiException(ErrorCode.INVALID_REQUEST, errors.getFirst());
            return warnings.isEmpty() ? null : warnings.getFirst();
        }
    }

    public static Polygon parse(Map<String,Object> input) {
        if (input == null || !"Polygon".equals(input.get("type"))
                || !(input.get("coordinates") instanceof List<?> rings) || rings.isEmpty()) throw invalid();
        for (Object ring : rings) {
            if (!(ring instanceof List<?> points) || points.size() < 4 || !java.util.Objects.equals(points.getFirst(), points.getLast()))
                throw invalid();
            for (Object item : points) {
                if (!(item instanceof List<?> pair) || pair.size() < 2
                        || !(pair.get(0) instanceof Number) || !(pair.get(1) instanceof Number)) throw invalid();
            }
        }
        Polygon area = GeoReader.readPolygonFromCoverageArea(input);
        if (area == null || area.isEmpty() || Arrays.stream(area.getCoordinates()).anyMatch(c ->
                !Double.isFinite(c.x) || !Double.isFinite(c.y) || Math.abs(c.x) > 180 || Math.abs(c.y) > 90)
                || !area.isValid()) throw invalid();
        return area;
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.INVALID_REQUEST, "Vui lòng vẽ đa giác khép kín, không tự cắt và có tọa độ hợp lệ.");
    }

    public static org.locationtech.jts.geom.Point representativePoint(Polygon area) {
        var point = area.getInteriorPoint();
        if (!area.contains(point)) throw invalid();
        // Match the map precision without moving the point out of a narrow polygon.
        var rounded = GeoReader.createPoint(Math.round(point.getX() * 1e7) / 1e7,
                Math.round(point.getY() * 1e7) / 1e7);
        return area.contains(rounded) ? rounded : point;
    }

    public Result preview(Map<String,Object> input) {
        try {
            return check(parse(input));
        } catch (ApiException e) {
            return Result.blocked(e.getMessage(), List.of());
        }
    }

    public String validateForOrder(Polygon area) {
        return check(area).warning();
    }

    public Result check(Polygon area) {
        return check(area, true);
    }

    // Draft autosaves recheck the operating policy without polling the external flight service.
    public Result checkRegion(Polygon area) {
        return check(area, false);
    }

    private Result check(Polygon area, boolean includeFlightWarnings) {
        var active = regions.findAllByActiveTrueOrderByPriorityDescCodeAsc();
        var region = active.stream().filter(r -> r.getServiceArea().covers(area)).findFirst();
        if (region.isEmpty()) {
            Geometry outside = area;
            for (ReviewRegionPolicy candidate : active) {
                if (outside.intersects(candidate.getServiceArea())) outside = outside.difference(candidate.getServiceArea());
            }
            var parts = new java.util.ArrayList<Map<String,Object>>();
            for (int i = 0; i < outside.getNumGeometries(); i++) {
                if (outside.getGeometryN(i) instanceof Polygon part && !part.isEmpty()) parts.add(GeoReader.toCoverageArea(part));
            }
            return Result.blocked("Vùng giám sát phải nằm trọn trong một vùng hoạt động.", parts);
        }
        var policy = region.get();
        double size = regions.measureSquareMeters(area.toText());
        if (!Double.isFinite(size) || size < policy.getMinMonitoringAreaM2() || size > policy.getMaxMonitoringAreaM2()) {
            return Result.blocked("Diện tích phải từ " + policy.getMinMonitoringAreaM2() + " đến "
                    + policy.getMaxMonitoringAreaM2() + " m² tại " + policy.getName() + ".", List.of());
        }
        var point = representativePoint(area);
        if (!includeFlightWarnings) return new Result("VALID", size, policy.getName(),
                new Position(point.getY(), point.getX()), List.of(), List.of(), List.of());
        var ban = flightBan.checkPolygon(GeoReader.toCoverageArea(area));
        // Intersection alone cannot establish that a permit is impossible.
        var overlap = ban.violatedAreaSquareMeters();
        List<String> warnings = List.of();
        if (!ban.available()) warnings = List.of("UNVERIFIED");
        else if (!ban.violatedZones().isEmpty() || (overlap != null && overlap > 0)) warnings = List.of("RESTRICTED");
        else if (overlap == null || !Double.isFinite(overlap) || overlap < 0) warnings = List.of("UNVERIFIED");
        return new Result(warnings.isEmpty() ? "VALID" : "WARNING", size, policy.getName(),
                new Position(point.getY(), point.getX()), warnings, List.of(), List.of());
    }
}
