package com.ondemandmonitoring.ai.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Minimal order, device-type catalog, and mission checklist payload for AI resource estimation. */
public record MissionResourceEstimateInput(
        String description,
        BigDecimal targetAreaM2,
        Double altitudeM,
        List<DeviceTypeSummary> deviceTypes,
        List<ChecklistItemInput> checklists) {

    public record DeviceTypeSummary(String code, String name, String description) {}

    public record ChecklistItemInput(
            String content,
            String description,
            Map<String, Integer> outputs) {}
}
