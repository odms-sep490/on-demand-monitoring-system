package com.ondemandmonitoring.order.draft;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.order.catalog.ObjectCatalog;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DraftValidatorTest {

  private static Map<String, Object> square() {
    return Map.of(
        "type",
        "Polygon",
        "coordinates",
        List.of(
            List.of(
                List.of(106.0, 10.0),
                List.of(106.003, 10.0),
                List.of(106.003, 10.003),
                List.of(106.0, 10.003),
                List.of(106.0, 10.0))));
  }

  private static ObjectCatalog.Selection catalog() {
    return new ObjectCatalog.Selection(
        1L,
        List.of(
            new ObjectCatalog.ObjectType(
                "BUILDING",
                "Nhà và công trình",
                "Buildings",
                "",
                "",
                "building",
                "#2563eb",
                1,
                true,
                true,
                BigDecimal.ONE,
                BigDecimal.ONE,
                List.of(new ObjectCatalog.Binding("HEIGHT", true))),
            new ObjectCatalog.ObjectType(
                "GREEN_SPACE",
                "Cây xanh",
                "Green space",
                "",
                "",
                "tree",
                "#16a34a",
                2,
                true,
                true,
                BigDecimal.ONE,
                BigDecimal.ONE,
                List.of(new ObjectCatalog.Binding("TREE_HEIGHT", false))),
            new ObjectCatalog.ObjectType(
                "WHOLE_AREA",
                "Toàn khu vực",
                "Whole area",
                "",
                "",
                "area",
                "#2563eb",
                0,
                false,
                true,
                BigDecimal.ONE,
                BigDecimal.ONE,
                List.of(new ObjectCatalog.Binding("HEIGHT", true)))),
        List.of(
            new ObjectCatalog.Field(
                "HEIGHT",
                "Chiều cao ước tính",
                "Estimated height",
                "",
                "",
                ObjectCatalog.Kind.DECIMAL,
                "m",
                BigDecimal.ZERO,
                BigDecimal.valueOf(120),
                List.of(),
                true),
            new ObjectCatalog.Field(
                "TREE_HEIGHT",
                "Chiều cao cây ước tính",
                "Estimated tree height",
                "",
                "",
                ObjectCatalog.Kind.DECIMAL,
                "m",
                BigDecimal.ZERO,
                BigDecimal.valueOf(120),
                List.of(),
                true)),
        new ObjectCatalog.Limits(true, 10, 8, 1, 20, 10, 100, 30, 5, 80, 5, 30, 10, 100, 10));
  }

  private static DraftValidator validator() {
    MonitoringAreaService areas = mock(MonitoringAreaService.class);
    OrderDraftRepository drafts = mock(OrderDraftRepository.class);
    when(areas.checkRegion(any()))
        .thenReturn(new MonitoringAreaService.Result("ALLOWED", null, null, null, List.of(), List.of(), List.of()));
    when(drafts.allMeetMinimum(any(), anyInt())).thenReturn(true);
    return new DraftValidator(areas, drafts);
  }

  @Test
  void requiresNonBlankNameAndDescriptionForEveryObjectIncludingWholeAreaWhenConfirmed() {
    DraftValidator validator = validator();
    OrderDraft.Area area = new OrderDraft.Area(square(), OrderDraft.Shape.RECTANGLE, null, 0, "TP.HCM");
    var missingDescWhole =
        new OrderDraft.Body(
            OrderDraft.Step.READY,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "WHOLE_AREA",
                    "Toàn khu vực",
                    "   ",
                    OrderDraft.Shape.WHOLE_AREA,
                    null,
                    Map.of())));
    assertThatThrownBy(() -> validator.validate(missingDescWhole, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Hãy nhập mô tả đối tượng.");

    var missingDescBuilding =
        new OrderDraft.Body(
            OrderDraft.Step.SERVICES,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "BUILDING",
                    "Tòa A",
                    "",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of())));
    assertThatThrownBy(() -> validator.validate(missingDescBuilding, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Hãy nhập mô tả đối tượng.");

    var missingHeight =
        new OrderDraft.Body(
            OrderDraft.Step.SERVICES,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "GREEN_SPACE",
                    "Công viên",
                    "Khảo sát tán cây",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of())));
    assertThatThrownBy(() -> validator.validate(missingHeight, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Vui lòng nhập Chiều cao cây ước tính để phục vụ xin phép bay.");

    var unknownHeight =
        new OrderDraft.Body(
            OrderDraft.Step.SERVICES,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "GREEN_SPACE",
                    "Công viên",
                    "Khảo sát tán cây",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of("TREE_HEIGHT", new OrderDraft.Answer(true, null)))));
    assertThatThrownBy(() -> validator.validate(unknownHeight, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Chiều cao cây ước tính là thông tin bắt buộc để phục vụ xin phép bay, không thể chọn Không rõ.");

    var tooTallBuilding =
        new OrderDraft.Body(
            OrderDraft.Step.OBJECTS,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "BUILDING",
                    "Tháp A",
                    "Kiểm tra mặt đứng",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of("HEIGHT", new OrderDraft.Answer(false, 121)))));
    assertThatThrownBy(() -> validator.validate(tooTallBuilding, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Chiều cao ước tính vượt quá giới hạn tối đa (120 m).");

    var negativeTreeHeight =
        new OrderDraft.Body(
            OrderDraft.Step.OBJECTS,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "GREEN_SPACE",
                    "Công viên",
                    "Khảo sát tán cây",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of("TREE_HEIGHT", new OrderDraft.Answer(false, -1)))));
    assertThatThrownBy(() -> validator.validate(negativeTreeHeight, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Chiều cao cây ước tính phải từ 0 m trở lên.");

    var validBuilding =
        new OrderDraft.Body(
            OrderDraft.Step.SERVICES,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "BUILDING",
                    "Tòa A",
                    "Kiểm tra mặt tiền và mái",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of("HEIGHT", new OrderDraft.Answer(false, 25)))));
    validator.validate(validBuilding, catalog(), Map.of());

    var missingHeightWhole =
        new OrderDraft.Body(
            OrderDraft.Step.READY,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "WHOLE_AREA",
                    "Toàn khu vực",
                    "Khảo sát ranh giới toàn khu",
                    OrderDraft.Shape.WHOLE_AREA,
                    null,
                    Map.of())));
    assertThatThrownBy(() -> validator.validate(missingHeightWhole, catalog(), Map.of()))
        .isInstanceOf(ApiException.class)
        .hasMessage("Vui lòng nhập Chiều cao ước tính để phục vụ xin phép bay.");

    var validWholeArea =
        new OrderDraft.Body(
            OrderDraft.Step.READY,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "WHOLE_AREA",
                    "Toàn khu vực",
                    "Khảo sát ranh giới toàn khu",
                    OrderDraft.Shape.WHOLE_AREA,
                    null,
                    Map.of("HEIGHT", new OrderDraft.Answer(false, 35)))));
    validator.validate(validWholeArea, catalog(), Map.of());

    var validTree =
        new OrderDraft.Body(
            OrderDraft.Step.SERVICES,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "GREEN_SPACE",
                    "Công viên",
                    "Khảo sát tán cây",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of("TREE_HEIGHT", new OrderDraft.Answer(false, 12)))));
    validator.validate(validTree, catalog(), Map.of());
  }

  @Test
  void allowsUnboundedNumericFieldsWithoutNullPointer() {
    var field =
        new ObjectCatalog.Field(
            "FLOORS",
            "Số tầng",
            "Floors",
            "",
            "",
            ObjectCatalog.Kind.INTEGER,
            "tầng",
            null,
            null,
            List.of(),
            true);
    var buildingWithFloors =
        new ObjectCatalog.ObjectType(
            "BUILDING",
            "Nhà và công trình",
            "Buildings",
            "",
            "",
            "building",
            "#2563eb",
            1,
            true,
            true,
            BigDecimal.ONE,
            BigDecimal.ONE,
            List.of(new ObjectCatalog.Binding("FLOORS", false), new ObjectCatalog.Binding("HEIGHT", true)));
    var selection =
        new ObjectCatalog.Selection(
            1L,
            List.of(buildingWithFloors),
            List.of(field, catalog().fields().getFirst()),
            catalog().settings());
    var area = new OrderDraft.Area(square(), OrderDraft.Shape.RECTANGLE, null, 0, "TP.HCM");
    var body =
        new OrderDraft.Body(
            OrderDraft.Step.READY,
            1L,
            area,
            List.of(
                new OrderDraft.Item(
                    UUID.randomUUID(),
                    "BUILDING",
                    "Tòa A",
                    "Mô tả tòa A",
                    OrderDraft.Shape.POLYGON,
                    square(),
                    Map.of(
                        "FLOORS", new OrderDraft.Answer(false, 5),
                        "HEIGHT", new OrderDraft.Answer(false, 25)))));
    validator().validate(body, selection, Map.of());
  }
}
