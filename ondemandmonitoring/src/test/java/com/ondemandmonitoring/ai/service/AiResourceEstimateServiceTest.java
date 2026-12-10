package com.ondemandmonitoring.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.ai.config.OpenRouterProperties;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.CombinationSupply;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.DailyAvailabilityEstimate;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.DeviceTypeEstimate;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.DeviceTypeMatch;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.ResourceRef;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.StaffAvailabilityEstimate;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.StaffRequirement;
import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput;
import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput.ChecklistItemInput;
import com.ondemandmonitoring.ai.dto.MissionResourceEstimateInput.DeviceTypeSummary;
import com.ondemandmonitoring.ai.service.MissionResourceEstimateInputService.MissionEstimateContext;
import com.ondemandmonitoring.ai.service.MissionResourceEstimateInputService.ScheduleWindow;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.resourcelifecycle.LifecycleContracts.EligibilityResponse;
import com.ondemandmonitoring.resourcelifecycle.service.ResourceEligibilityService;
import com.ondemandmonitoring.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

class AiResourceEstimateServiceTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(
            ZonedDateTime.of(2026, 12, 10, 10, 0, 0, 0, AiResourceEstimateService.ZONE).toInstant(),
            AiResourceEstimateService.ZONE);

    private final MissionResourceEstimateInputService inputService = mock(MissionResourceEstimateInputService.class);
    private final ChatModel chatModel = mock(ChatModel.class);
    private final OpenRouterProperties properties = new OpenRouterProperties();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DeviceCombinationAvailabilityQuery availabilityQuery =
            mock(DeviceCombinationAvailabilityQuery.class);
    private final DailyStaffAvailabilityQuery staffAvailabilityQuery =
            mock(DailyStaffAvailabilityQuery.class);
    private final DeviceCombinationMatcher matcher = new DeviceCombinationMatcher();
    private final ResourceEligibilityService eligibilityService = mock(ResourceEligibilityService.class);
    private AiResourceEstimateService service;

    private final MissionResourceEstimateInput sampleInput = new MissionResourceEstimateInput(
            "Giám sát trang trại điện mặt trời",
            new BigDecimal("25000.00"),
            50.0,
            List.of(
                    new DeviceTypeSummary("RGB_DRONE", "RGB Drone", "Chụp ảnh và quay video độ phân giải cao"),
                    new DeviceTypeSummary("THERMAL_DRONE", "Thermal Drone", "Quét nhiệt hồng ngoại tấm pin")),
            List.of(
                    new ChecklistItemInput("Chụp toàn cảnh khu pin", "Chụp ảnh trực giao khu A", Map.of("image", 4)),
                    new ChecklistItemInput("Quét nhiệt tấm pin", "Phát hiện điểm nóng bất thường", Map.of("image", 6, "video", 1))));

    private final ScheduleWindow futureWindow = new ScheduleWindow(
            LocalDate.of(2026, 12, 11),
            LocalDate.of(2026, 12, 13),
            LocalTime.of(8, 0),
            LocalTime.of(11, 0));

    @BeforeEach
    void setup() {
        properties.setApiKey("test-openrouter-key");
        properties.setModel("openrouter/free");
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().model("openrouter/free").build());
        service = new AiResourceEstimateService(
                inputService,
                ChatClient.builder(chatModel),
                properties,
                objectMapper,
                availabilityQuery,
                staffAvailabilityQuery,
                matcher,
                eligibilityService,
                FIXED_CLOCK);
        when(inputService.loadContext("mission-1"))
                .thenReturn(new MissionEstimateContext(sampleInput, futureWindow));
        when(eligibilityService.evaluateStaffEligibility(any(), any(), any(), any())).thenReturn(ELIGIBLE);
        when(eligibilityService.evaluateDeviceEligibility(any(), any(), any())).thenReturn(ELIGIBLE);
    }

    private static final EligibilityResponse ELIGIBLE =
            new EligibilityResponse(true, "ELIGIBLE", List.of(), List.of(), Map.of());

    @Test
    void dropsStaffAndDevicesThatAssignmentWouldRejectForThatDay() {
        respond("stop", """
                {"devicesByType":[{"deviceTypeCode":"RGB_DRONE","quantity":2}],"reason":"Cần 2 RGB_DRONE."}
                """);
        LocalDate day1 = LocalDate.of(2026, 12, 11);
        when(inputService.loadContext("mission-1")).thenReturn(new MissionEstimateContext(
                sampleInput, new ScheduleWindow(day1, day1, LocalTime.of(8, 0), LocalTime.of(11, 0))));
        when(availabilityQuery.findDailyCombinations(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of(day1, List.of(new CombinationSupply(List.of("RGB_DRONE"), 2,
                        List.of(new ResourceRef("d1", "Drone 1"), new ResourceRef("d2", "Drone 2"))))));
        when(staffAvailabilityQuery.findDailyAvailableStaff(any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of(day1, staff(2)));
        EligibilityResponse blocked = new EligibilityResponse(
                false, "BLOCKED", List.of("DAILY_WORKLOAD_LIMIT_EXCEEDED"), List.of(), Map.of());
        Instant slotStart = ZonedDateTime.of(2026, 12, 11, 8, 0, 0, 0, AiResourceEstimateService.ZONE).toInstant();
        Instant slotEnd = ZonedDateTime.of(2026, 12, 11, 11, 0, 0, 0, AiResourceEstimateService.ZONE).toInstant();
        when(eligibilityService.evaluateStaffEligibility("staff-1", slotStart, slotEnd, "mission-1"))
                .thenReturn(blocked);
        when(eligibilityService.evaluateDeviceEligibility("d2", slotStart, slotEnd)).thenReturn(blocked);

        DailyAvailabilityEstimate day = service.estimate("mission-1").dailyAvailability().get(0);

        assertThat(day.staff().availableStaff()).containsExactly(new ResourceRef("staff-2", "Staff 2"));
        assertThat(day.staff().availableStaffCount()).isEqualTo(1);
        assertThat(day.availableCombinations()).containsExactly(
                new CombinationSupply(List.of("RGB_DRONE"), 1, List.of(new ResourceRef("d1", "Drone 1"))));
        assertThat(day.matchedTotalDevices()).isEqualTo(1);
    }

    @Test
    void estimatesDemandFromAiAndMatchesDailyDbCombinationsWithRatios() {
        respond("stop", """
                {
                  "devicesByType": [
                    { "deviceTypeCode": "RGB_DRONE", "quantity": 1 },
                    { "deviceTypeCode": "THERMAL_DRONE", "quantity": 2 }
                  ],
                  "reason": "Triển khai song song 1 RGB_DRONE và 2 THERMAL_DRONE để hoàn thành đồng thời 2 checklist trên diện tích 25.000 m²."
                }
                """);

        LocalDate day1 = LocalDate.of(2026, 12, 11);
        LocalDate day2 = LocalDate.of(2026, 12, 12);
        LocalDate day3 = LocalDate.of(2026, 12, 13);
        when(availabilityQuery.findDailyCombinations(
                eq("mission-1"),
                eq(Set.of("RGB_DRONE", "THERMAL_DRONE")),
                eq(day1),
                eq(day3),
                eq(LocalTime.of(8, 0)),
                eq(LocalTime.of(11, 0)),
                eq(AiResourceEstimateService.ZONE)))
                .thenReturn(Map.of(
                        day1, List.of(
                                new CombinationSupply(List.of("RGB_DRONE", "THERMAL_DRONE"), 1),
                                new CombinationSupply(List.of("RGB_DRONE"), 1),
                                new CombinationSupply(List.of("THERMAL_DRONE"), 1)),
                        day2, List.of(
                                new CombinationSupply(List.of("RGB_DRONE", "THERMAL_DRONE"), 2))));
        // Required staff = 3 devices (pilots) + 3 support roles = 6 total staff
        when(staffAvailabilityQuery.findDailyAvailableStaff(
                eq("mission-1"),
                eq(day1),
                eq(day3),
                eq(LocalTime.of(8, 0)),
                eq(LocalTime.of(11, 0)),
                eq(AiResourceEstimateService.ZONE)))
                .thenReturn(Map.of(
                        day1, staff(9), // surplus -> capped at 6/6 (1.0000)
                        day2, staff(4))); // shortage -> 4/6 (0.6667), shortage 2; day3 missing -> 0/6

        AiResourceEstimateResponse response = service.estimate("mission-1");

        assertThat(response.devicesByType()).containsExactly(
                new DeviceTypeEstimate("RGB_DRONE", 1),
                new DeviceTypeEstimate("THERMAL_DRONE", 2));
        assertThat(response.reason()).contains("Triển khai song song");
        assertThat(response.staffRequirement()).isEqualTo(new StaffRequirement(3, 3, 6));
        assertThat(response.dateFrom()).isEqualTo(day1);
        assertThat(response.dateTo()).isEqualTo(day3);
        assertThat(response.startTime()).isEqualTo(LocalTime.of(8, 0));
        assertThat(response.endTime()).isEqualTo(LocalTime.of(11, 0));
        assertThat(response.dailyAvailability()).hasSize(3);

        // Day 1: 3/3 devices AND 9 available staff (>= 6 required -> capped 6/6, 1.0000)
        DailyAvailabilityEstimate d1 = response.dailyAvailability().get(0);
        assertThat(d1.date()).isEqualTo(day1);
        assertThat(d1.requiredTotalDevices()).isEqualTo(3);
        assertThat(d1.matchedTotalDevices()).isEqualTo(3);
        assertThat(d1.fulfillmentRatio()).isEqualByComparingTo("1.0000");
        assertThat(d1.fullySatisfied()).isTrue();
        assertThat(d1.availableCombinations()).hasSize(3);
        assertThat(d1.staff()).isEqualTo(new StaffAvailabilityEstimate(
                3, 3, 6, 9, 6, 0, new BigDecimal("1.0000"), true, staff(9)));
        assertThat(d1.overallFullySatisfied()).isTrue();

        // Day 2: 2/3 devices AND 4/6 staff (0.6667, shortage 2)
        DailyAvailabilityEstimate d2 = response.dailyAvailability().get(1);
        assertThat(d2.date()).isEqualTo(day2);
        assertThat(d2.matchedTotalDevices()).isEqualTo(2);
        assertThat(d2.fulfillmentRatio()).isEqualByComparingTo("0.6667");
        assertThat(d2.fullySatisfied()).isFalse();
        assertThat(d2.byDeviceType()).containsExactly(
                new DeviceTypeMatch("RGB_DRONE", 1, 1, 0, new BigDecimal("1.0000")),
                new DeviceTypeMatch("THERMAL_DRONE", 2, 1, 1, new BigDecimal("0.5000")));
        assertThat(d2.staff()).isEqualTo(new StaffAvailabilityEstimate(
                3, 3, 6, 4, 4, 2, new BigDecimal("0.6667"), false, staff(4)));
        assertThat(d2.overallFullySatisfied()).isFalse();

        // Day 3: no DB rows returned -> 0/3 devices and 0/6 staff (0.0000)
        DailyAvailabilityEstimate d3 = response.dailyAvailability().get(2);
        assertThat(d3.date()).isEqualTo(day3);
        assertThat(d3.matchedTotalDevices()).isZero();
        assertThat(d3.fulfillmentRatio()).isEqualByComparingTo("0.0000");
        assertThat(d3.fullySatisfied()).isFalse();
        assertThat(d3.availableCombinations()).isEmpty();
        assertThat(d3.staff()).isEqualTo(new StaffAvailabilityEstimate(
                3, 3, 6, 0, 0, 6, new BigDecimal("0.0000"), false, staff(0)));
        assertThat(d3.overallFullySatisfied()).isFalse();

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        String sentPrompt = promptCaptor.getValue().getContents();
        assertThat(sentPrompt)
                .contains("SONG SONG")
                .contains("25000.00")
                .contains("THERMAL_DRONE")
                .contains("\"image\" : 4")
                .contains("devicesByType");
    }

    @Test
    void clampsPastDatesAndSkipsTodaysAlreadyPassedTimeWindow() {
        // Clock is 2026-12-10 10:00; startTime 08:00 already passed today, so effective start is 2026-12-11.
        ScheduleWindow pastStartingWindow = new ScheduleWindow(
                LocalDate.of(2026, 12, 8),
                LocalDate.of(2026, 12, 12),
                LocalTime.of(8, 0),
                LocalTime.of(11, 0));
        when(inputService.loadContext("mission-1"))
                .thenReturn(new MissionEstimateContext(sampleInput, pastStartingWindow));
        respond("stop", """
                {"devicesByType":[{"deviceTypeCode":"RGB_DRONE","quantity":1}],"reason":"Đủ 1 thiết bị RGB."}
                """);
        when(availabilityQuery.findDailyCombinations(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of());
        when(staffAvailabilityQuery.findDailyAvailableStaff(any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of());

        AiResourceEstimateResponse response = service.estimate("mission-1");

        assertThat(response.dateFrom()).isEqualTo(LocalDate.of(2026, 12, 11));
        assertThat(response.dateTo()).isEqualTo(LocalDate.of(2026, 12, 12));
        assertThat(response.dailyAvailability()).hasSize(2);
        assertThat(response.staffRequirement()).isEqualTo(new StaffRequirement(1, 3, 4));
    }

    @Test
    void separatesDeviceSatisfactionFromStaffSatisfactionAndOverallFlag() {
        respond("stop", """
                {"devicesByType":[{"deviceTypeCode":"RGB_DRONE","quantity":2}],"reason":"Cần 2 RGB_DRONE."}
                """);
        LocalDate day1 = LocalDate.of(2026, 12, 11);
        ScheduleWindow oneDayWindow = new ScheduleWindow(day1, day1, LocalTime.of(8, 0), LocalTime.of(11, 0));
        when(inputService.loadContext("mission-1"))
                .thenReturn(new MissionEstimateContext(sampleInput, oneDayWindow));
        when(availabilityQuery.findDailyCombinations(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of(day1, List.of(new CombinationSupply(List.of("RGB_DRONE"), 2))));
        // 2 devices + 3 support = 5 staff required, only 4 available
        when(staffAvailabilityQuery.findDailyAvailableStaff(any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of(day1, staff(4)));

        AiResourceEstimateResponse response = service.estimate("mission-1");
        DailyAvailabilityEstimate day = response.dailyAvailability().get(0);

        assertThat(day.fullySatisfied()).isTrue();
        assertThat(day.fulfillmentRatio()).isEqualByComparingTo("1.0000");
        assertThat(day.staff().requiredTotalStaff()).isEqualTo(5);
        assertThat(day.staff().availableStaffCount()).isEqualTo(4);
        assertThat(day.staff().matchedStaffCount()).isEqualTo(4);
        assertThat(day.staff().shortageStaffCount()).isEqualTo(1);
        assertThat(day.staff().fulfillmentRatio()).isEqualByComparingTo("0.8000");
        assertThat(day.staff().fullySatisfied()).isFalse();
        assertThat(day.overallFullySatisfied()).isFalse();
    }

    @Test
    void rejectsExpiredDateRangeOrInvalidTimeWindowBeforeCallingAi() {
        ScheduleWindow expired = new ScheduleWindow(
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 10),
                LocalTime.of(8, 0),
                LocalTime.of(11, 0));
        when(inputService.loadContext("mission-1"))
                .thenReturn(new MissionEstimateContext(sampleInput, expired));

        assertThatThrownBy(() -> service.estimate("mission-1"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST));
        verifyNoInteractions(chatModel, availabilityQuery, staffAvailabilityQuery);
    }

    @Test
    void failsFastWhenApiKeyIsNotConfigured() {
        properties.setApiKey("   ");

        assertThatThrownBy(() -> service.estimate("mission-1"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_PROVIDER_UNAVAILABLE));
        verifyNoInteractions(inputService, chatModel, availabilityQuery, staffAvailabilityQuery);
    }

    @Test
    void rejectsWhenNoDeviceTypesAreConfigured() {
        MissionResourceEstimateInput emptyCatalog = new MissionResourceEstimateInput(
                "Mô tả", new BigDecimal("1000.00"), 30.0, List.of(), List.of());
        when(inputService.loadContext("mission-1"))
                .thenReturn(new MissionEstimateContext(emptyCatalog, futureWindow));

        assertThatThrownBy(() -> service.estimate("mission-1"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST));
        verifyNoInteractions(chatModel, availabilityQuery, staffAvailabilityQuery);
    }

    @Test
    void rejectsTruncatedLengthResponse() {
        respond("length", "{\"devicesByType\":[{\"deviceTypeCode\":\"RGB_DRONE\",\"quantity\":1}],\"reason\":\"ok\"}");

        assertThatThrownBy(() -> service.estimate("mission-1"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_RESPONSE_INVALID));
        verifyNoInteractions(availabilityQuery, staffAvailabilityQuery);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not-json",
            "{\"devicesByType\":[],\"reason\":\"Không có thiết bị\"}",
            "{\"devicesByType\":[{\"deviceTypeCode\":\"UNKNOWN_DRONE\",\"quantity\":1}],\"reason\":\"Lý do\"}",
            "{\"devicesByType\":[{\"deviceTypeCode\":\"RGB_DRONE\",\"quantity\":1},{\"deviceTypeCode\":\"RGB_DRONE\",\"quantity\":2}],\"reason\":\"Trùng mã\"}",
            "{\"devicesByType\":[{\"deviceTypeCode\":\"RGB_DRONE\",\"quantity\":0}],\"reason\":\"Số lượng bằng 0\"}",
            "{\"devicesByType\":[{\"deviceTypeCode\":\"RGB_DRONE\",\"quantity\":101}],\"reason\":\"Vượt giới hạn\"}",
            "{\"devicesByType\":[{\"deviceTypeCode\":\"RGB_DRONE\",\"quantity\":1}],\"reason\":\"   \"}"
    })
    void rejectsInvalidStructuredOutputs(String content) {
        respond("stop", content);

        assertThatThrownBy(() -> service.estimate("mission-1"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_RESPONSE_INVALID));
        verifyNoInteractions(availabilityQuery, staffAvailabilityQuery);
    }

    @Test
    void wrapsProviderRuntimeErrorsAsProviderUnavailable() {
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("Upstream timeout"));

        assertThatThrownBy(() -> service.estimate("mission-1"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_PROVIDER_UNAVAILABLE));
        verifyNoInteractions(availabilityQuery, staffAvailabilityQuery);
    }

    private static List<ResourceRef> staff(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(index -> new ResourceRef("staff-" + index, "Staff " + index))
                .toList();
    }

    private void respond(String finishReason, String content) {
        Generation generation = new Generation(
                new AssistantMessage(content),
                ChatGenerationMetadata.builder().finishReason(finishReason).build());
        ChatResponse response = new ChatResponse(
                List.of(generation),
                ChatResponseMetadata.builder().model("vendor/test-model").build());
        when(chatModel.call(any(Prompt.class))).thenReturn(response);
    }
}
