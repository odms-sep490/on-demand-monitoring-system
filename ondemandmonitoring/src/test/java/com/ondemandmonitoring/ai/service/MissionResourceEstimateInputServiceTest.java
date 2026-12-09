package com.ondemandmonitoring.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.device.domain.DeviceType;
import com.ondemandmonitoring.device.repository.DeviceTypeRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionChecklistAssignment;
import com.ondemandmonitoring.mission.repository.MissionChecklistAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.order.domain.ChecklistGuidanceContent;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.enums.RequiredEvidenceType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;

class MissionResourceEstimateInputServiceTest {
    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326);

    private final MissionRepository missions = mock(MissionRepository.class);
    private final MissionChecklistAssignmentRepository checklistAssignments =
            mock(MissionChecklistAssignmentRepository.class);
    private final DeviceTypeRepository deviceTypes = mock(DeviceTypeRepository.class);
    private final MissionResourceEstimateInputService service =
            new MissionResourceEstimateInputService(missions, checklistAssignments, deviceTypes);

    @Test
    void buildsMinimalInputWithPolygonAreaOutputsAndCatalogDeviceTypes() {
        Order order = new Order();
        order.setId("order-1");
        order.setDescription("  Giám sát nhà xưởng khu công nghiệp  ");
        order.setAltitudeM(45.0);
        order.setTargetArea(squareNearHcm(0.001));

        Mission mission = new Mission();
        mission.setId("mission-1");
        mission.setOrder(order);

        OrderChecklistItem templateItem = new OrderChecklistItem();
        templateItem.setId("chk-1");
        templateItem.setSourceType(OrderChecklistSourceType.SERVICE_TEMPLATE);
        templateItem.setContent("Chụp nhiệt mái nhà xưởng");
        templateItem.setDescriptionSnapshot("Quét toàn bộ mái tìm điểm nóng");
        templateItem.setEvidencePolicyVersion(3);
        templateItem.setMinimumImageCount(4);
        templateItem.setMinimumVideoCount(1);

        OrderChecklistItem customItem = new OrderChecklistItem();
        customItem.setId("chk-2");
        customItem.setSourceType(OrderChecklistSourceType.CUSTOMER_CUSTOM);
        customItem.setContent("Quay tổng quan hàng rào");
        customItem.setCustomGuidance(new ChecklistGuidanceContent(
                "Bay dọc chu vi hàng rào phía đông", List.of(), List.of(), List.of()));
        customItem.setEvidencePolicyVersion(2);
        customItem.setMinimumEvidenceCount(2);
        customItem.setRequiredEvidenceType(RequiredEvidenceType.VIDEO);

        MissionChecklistAssignment a1 = new MissionChecklistAssignment();
        a1.setOrderChecklistItem(templateItem);
        MissionChecklistAssignment a2 = new MissionChecklistAssignment();
        a2.setOrderChecklistItem(customItem);

        when(missions.findByIdWithOrder("mission-1")).thenReturn(Optional.of(mission));
        when(checklistAssignments.findByMissionIdAndRemovedAtIsNullOrderByDisplayOrderAscIdAsc("mission-1"))
                .thenReturn(List.of(a1, a2));
        when(deviceTypes.findAll()).thenReturn(List.of(
                new DeviceType("THERMAL_DRONE", "Thermal Drone", "Camera nhiệt hồng ngoại"),
                new DeviceType("RGB_DRONE", "RGB Drone", "Camera quang học độ phân giải cao")));

        MissionResourceEstimateInput input = service.buildInput("mission-1");

        assertThat(input.description()).isEqualTo("Giám sát nhà xưởng khu công nghiệp");
        assertThat(input.altitudeM()).isEqualTo(45.0);
        assertThat(input.targetAreaM2()).isBetween(new BigDecimal("11500.00"), new BigDecimal("12500.00"));
        assertThat(input.deviceTypes()).extracting(MissionResourceEstimateInput.DeviceTypeSummary::code)
                .containsExactly("RGB_DRONE", "THERMAL_DRONE");
        assertThat(input.checklists()).hasSize(2);
        assertThat(input.checklists().get(0).content()).isEqualTo("Chụp nhiệt mái nhà xưởng");
        assertThat(input.checklists().get(0).description()).isEqualTo("Quét toàn bộ mái tìm điểm nóng");
        assertThat(input.checklists().get(0).outputs()).containsExactlyInAnyOrderEntriesOf(Map.of("image", 4, "video", 1));
        assertThat(input.checklists().get(1).description()).isEqualTo("Bay dọc chu vi hàng rào phía đông");
        assertThat(input.checklists().get(1).outputs()).containsExactlyInAnyOrderEntriesOf(Map.of("video", 2));
    }

    @Test
    void calculatesPolygonAreaAccountingForHolesAndNullPolygon() {
        assertThat(MissionResourceEstimateInputService.calculateTargetAreaM2(null)).isNull();

        Polygon solid = squareNearHcm(0.002);
        BigDecimal solidArea = MissionResourceEstimateInputService.calculateTargetAreaM2(solid);

        LinearRing hole = ring(106.7005, 10.7705, 0.001);
        Polygon withHole = GEOMETRY_FACTORY.createPolygon(solid.getExteriorRing(), new LinearRing[]{hole});
        withHole.setSRID(4326);
        BigDecimal holedArea = MissionResourceEstimateInputService.calculateTargetAreaM2(withHole);

        // 0.001x0.001 hole removes exactly 25% of a 0.002x0.002 square.
        assertThat(holedArea).isLessThan(solidArea);
        assertThat(holedArea.doubleValue() / solidArea.doubleValue()).isBetween(0.74, 0.76);
    }

    @Test
    void extractsLegacyEvidencePolicyOutputsCorrectly() {
        OrderChecklistItem bothWithExtra = new OrderChecklistItem();
        bothWithExtra.setId("chk-legacy-1");
        bothWithExtra.setEvidencePolicyVersion(2);
        bothWithExtra.setMinimumEvidenceCount(4);
        bothWithExtra.setRequiredEvidenceType(RequiredEvidenceType.IMAGE_AND_VIDEO);

        assertThat(MissionResourceEstimateInputService.extractOutputs(bothWithExtra))
                .containsExactlyInAnyOrderEntriesOf(Map.of("image", 1, "video", 1, "image_or_video", 2));

        OrderChecklistItem v1 = new OrderChecklistItem();
        v1.setId("chk-legacy-2");
        v1.setEvidencePolicyVersion(1);
        v1.setMinimumEvidenceCount(3);
        v1.setRequiredEvidenceType(RequiredEvidenceType.IMAGE);

        assertThat(MissionResourceEstimateInputService.extractOutputs(v1))
                .containsExactlyInAnyOrderEntriesOf(Map.of("image_or_video", 3));
    }

    @Test
    void throwsWhenMissionDoesNotExist() {
        when(missions.findByIdWithOrder("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.buildInput("missing"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
    }

    private static Polygon squareNearHcm(double deltaDeg) {
        Polygon polygon = GEOMETRY_FACTORY.createPolygon(ring(106.7000, 10.7700, deltaDeg));
        polygon.setSRID(4326);
        return polygon;
    }

    private static LinearRing ring(double lon, double lat, double delta) {
        return GEOMETRY_FACTORY.createLinearRing(new Coordinate[]{
                new Coordinate(lon, lat),
                new Coordinate(lon + delta, lat),
                new Coordinate(lon + delta, lat + delta),
                new Coordinate(lon, lat + delta),
                new Coordinate(lon, lat)
        });
    }
}
