package com.ondemandmonitoring.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.CombinationSupply;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.DeviceTypeMatch;
import com.ondemandmonitoring.ai.service.DeviceCombinationMatcher.MatchResult;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DeviceCombinationMatcherTest {
    private final DeviceCombinationMatcher matcher = new DeviceCombinationMatcher();

    @Test
    void swapsMultiCapabilityDeviceInsteadOfFailingLikeGreedy() {
        // Need 1 IMAGE and 1 VIDEO; {VIDEO, IMAGE} appears first to trap naive greedy assignment.
        Map<String, Integer> demands = orderedMap("IMAGE", 1, "VIDEO", 1);
        List<CombinationSupply> supplies = List.of(
                new CombinationSupply(List.of("VIDEO", "IMAGE"), 1),
                new CombinationSupply(List.of("IMAGE"), 1));

        MatchResult result = matcher.match(demands, supplies);

        assertThat(result.requiredTotalDevices()).isEqualTo(2);
        assertThat(result.matchedTotalDevices()).isEqualTo(2);
        assertThat(result.fulfillmentRatio()).isEqualByComparingTo("1.0000");
        assertThat(result.fullySatisfied()).isTrue();
        assertThat(result.byDeviceType()).containsExactly(
                new DeviceTypeMatch("IMAGE", 1, 1, 0, new BigDecimal("1.0000")),
                new DeviceTypeMatch("VIDEO", 1, 1, 0, new BigDecimal("1.0000")));
    }

    @Test
    void handlesMultiStepAugmentingSwapChain() {
        // Chain: {A, B} -> B, {B, C} -> C, {A} -> A (requires 2-step reassignment if {A,B} initially took A).
        Map<String, Integer> demands = orderedMap("A", 1, "B", 1, "C", 1);
        List<CombinationSupply> supplies = List.of(
                new CombinationSupply(List.of("A", "B"), 1),
                new CombinationSupply(List.of("B", "C"), 1),
                new CombinationSupply(List.of("A"), 1));

        MatchResult result = matcher.match(demands, supplies);

        assertThat(result.matchedTotalDevices()).isEqualTo(3);
        assertThat(result.fulfillmentRatio()).isEqualByComparingTo("1.0000");
        assertThat(result.fullySatisfied()).isTrue();
    }

    @Test
    void phaseOnePrioritizesCoveringEveryDeviceTypeWhenShortOfSupply() {
        // Need 2 IMAGE and 2 THERMAL, but only 2 shared {IMAGE, THERMAL} devices exist.
        // Phase 1 ensures 1 IMAGE + 1 THERMAL instead of starving THERMAL (2 IMAGE + 0 THERMAL).
        Map<String, Integer> demands = orderedMap("IMAGE", 2, "THERMAL", 2);
        List<CombinationSupply> supplies = List.of(
                new CombinationSupply(List.of("IMAGE", "THERMAL"), 2));

        MatchResult result = matcher.match(demands, supplies);

        assertThat(result.requiredTotalDevices()).isEqualTo(4);
        assertThat(result.matchedTotalDevices()).isEqualTo(2);
        assertThat(result.fulfillmentRatio()).isEqualByComparingTo("0.5000");
        assertThat(result.fullySatisfied()).isFalse();
        assertThat(result.byDeviceType()).containsExactly(
                new DeviceTypeMatch("IMAGE", 2, 1, 1, new BigDecimal("0.5000")),
                new DeviceTypeMatch("THERMAL", 2, 1, 1, new BigDecimal("0.5000")));
    }

    @Test
    void computesPartialRatioWithMultipleBundlesAndMultiplicity() {
        Map<String, Integer> demands = orderedMap("IMAGE", 3, "VIDEO", 2, "THERMAL", 1);
        List<CombinationSupply> supplies = List.of(
                new CombinationSupply(List.of("IMAGE", "VIDEO"), 2),
                new CombinationSupply(List.of("IMAGE"), 1),
                new CombinationSupply(List.of("THERMAL"), 1),
                new CombinationSupply(List.of("UNRELATED"), 5));

        MatchResult result = matcher.match(demands, supplies);

        assertThat(result.requiredTotalDevices()).isEqualTo(6);
        assertThat(result.matchedTotalDevices()).isEqualTo(4);
        assertThat(result.fulfillmentRatio()).isEqualByComparingTo("0.6667");
        assertThat(result.fullySatisfied()).isFalse();
        assertThat(result.byDeviceType().get(2))
                .isEqualTo(new DeviceTypeMatch("THERMAL", 1, 1, 0, new BigDecimal("1.0000")));
    }

    @Test
    void returnsZeroMatchWhenNoSuppliesAreAvailable() {
        Map<String, Integer> demands = orderedMap("IMAGE", 2, "VIDEO", 1);

        MatchResult result = matcher.match(demands, List.of());

        assertThat(result.requiredTotalDevices()).isEqualTo(3);
        assertThat(result.matchedTotalDevices()).isZero();
        assertThat(result.fulfillmentRatio()).isEqualByComparingTo("0.0000");
        assertThat(result.fullySatisfied()).isFalse();
        assertThat(result.byDeviceType()).containsExactly(
                new DeviceTypeMatch("IMAGE", 2, 0, 2, new BigDecimal("0.0000")),
                new DeviceTypeMatch("VIDEO", 1, 0, 1, new BigDecimal("0.0000")));
    }

    private static Map<String, Integer> orderedMap(Object... pairs) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }
}
