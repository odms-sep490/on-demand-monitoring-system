package com.ondemandmonitoring.ai.service;

import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput;
import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput.ChecklistItemInput;
import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput.DeviceTypeSummary;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy;
import com.ondemandmonitoring.device.domain.DeviceType;
import com.ondemandmonitoring.device.repository.DeviceTypeRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionChecklistAssignment;
import com.ondemandmonitoring.mission.repository.MissionChecklistAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Builds the minimal Mission + Order input record consumed by AI resource estimation. */
@Service
@RequiredArgsConstructor
public class MissionResourceEstimateInputService {
    private static final double METERS_PER_DEGREE_LON_EQUATOR = 111_320d;
    private static final double METERS_PER_DEGREE_LAT = 110_540d;
    private static final int MAX_TEXT_LENGTH = 2000;

    private final MissionRepository missions;
    private final MissionChecklistAssignmentRepository missionChecklistAssignments;
    private final DeviceTypeRepository deviceTypes;

    @Transactional(readOnly = true)
    public MissionResourceEstimateInput buildInput(String missionId) {
        return loadContext(missionId).input();
    }

    @Transactional(readOnly = true)
    public MissionEstimateContext loadContext(String missionId) {
        Mission mission = missions.findByIdWithOrder(missionId)
                .orElseThrow(() -> new ApiException(ErrorCode.MISSION_NOT_FOUND));
        Order order = mission.getOrder();

        List<DeviceTypeSummary> catalogTypes = deviceTypes.findAll().stream()
                .sorted(Comparator.comparing(DeviceType::getCode, Comparator.nullsLast(String::compareTo)))
                .filter(type -> type.getCode() != null && !type.getCode().isBlank())
                .map(type -> new DeviceTypeSummary(
                        type.getCode().strip(),
                        trimToLimit(type.getName(), 200),
                        trimToLimit(type.getDescription(), 500)))
                .toList();

        List<ChecklistItemInput> checklists = missionChecklistAssignments
                .findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc(missionId).stream()
                .map(MissionChecklistAssignment::getOrderChecklistItem)
                .map(item -> {
                    String effectiveDesc = item.getEffectiveDescription() != null
                            ? item.getEffectiveDescription()
                            : item.getDescriptionSnapshot();
                    return new ChecklistItemInput(
                            trimToLimit(item.getContent(), 500),
                            trimToLimit(effectiveDesc, MAX_TEXT_LENGTH),
                            extractOutputs(item));
                })
                .toList();

        MissionResourceEstimateInput input = new MissionResourceEstimateInput(
                trimToLimit(order.getDescription(), MAX_TEXT_LENGTH),
                calculateTargetAreaM2(order.getTargetArea()),
                order.getAltitudeM(),
                catalogTypes,
                checklists);
        ScheduleWindow scheduleWindow = new ScheduleWindow(
                order.getPreferredDateFrom(),
                order.getPreferredDateTo(),
                order.getStartTime(),
                order.getEndTime());
        return new MissionEstimateContext(input, scheduleWindow);
    }

    public record MissionEstimateContext(
            MissionResourceEstimateInput input,
            ScheduleWindow scheduleWindow) {}

    public record ScheduleWindow(
            LocalDate preferredDateFrom,
            LocalDate preferredDateTo,
            LocalTime startTime,
            LocalTime endTime) {}

    /**
     * Converts JTS {@link Polygon#getArea()} on WGS84 (SRID 4326, square degrees) into approximate
     * square meters using the centroid latitude scale factor.
     */
    static BigDecimal calculateTargetAreaM2(Polygon polygon) {
        if (polygon == null || polygon.isEmpty()) {
            return null;
        }
        double rawAreaDeg2 = polygon.getArea();
        if (!Double.isFinite(rawAreaDeg2) || rawAreaDeg2 <= 0d) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        Point centroid = polygon.getCentroid();
        if (centroid == null || centroid.isEmpty()) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        double avgLatRad = Math.toRadians(centroid.getY());
        double areaM2 = rawAreaDeg2 * METERS_PER_DEGREE_LON_EQUATOR * METERS_PER_DEGREE_LAT * Math.cos(avgLatRad);
        if (!Double.isFinite(areaM2) || areaM2 <= 0d) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(areaM2).setScale(2, RoundingMode.HALF_UP);
    }

    static Map<String, Integer> extractOutputs(OrderChecklistItem item) {
        DeliveryMediaQuantityPolicy.Requirement requirement = DeliveryMediaQuantityPolicy.requirement(item);
        Map<String, Integer> outputs = new LinkedHashMap<>();
        if (requirement.images() > 0) {
            outputs.put("image", requirement.images());
        }
        if (requirement.videos() > 0) {
            outputs.put("video", requirement.videos());
        }
        int flexible = requirement.total() - requirement.images() - requirement.videos();
        if (flexible > 0) {
            outputs.put("image_or_video", flexible);
        }
        return Collections.unmodifiableMap(outputs);
    }

    private static String trimToLimit(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        return stripped.length() <= maxLength ? stripped : stripped.substring(0, maxLength);
    }
}
