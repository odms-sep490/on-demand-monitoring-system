package com.ondemandmonitoring.ai.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

public record AiResourceEstimateResponse(
        List<DeviceTypeEstimate> devicesByType,
        String reason,
        StaffRequirement staffRequirement,
        LocalDate dateFrom,
        LocalDate dateTo,
        LocalTime startTime,
        LocalTime endTime,
        List<DailyAvailabilityEstimate> dailyAvailability) {

    public record DeviceTypeEstimate(
            String deviceTypeCode,
            int quantity) {}

    public record StaffRequirement(
            int requiredPilotStaff,
            int requiredSupportStaff,
            int requiredTotalStaff) {}

    public record DailyAvailabilityEstimate(
            LocalDate date,
            int requiredTotalDevices,
            int matchedTotalDevices,
            BigDecimal fulfillmentRatio,
            boolean fullySatisfied,
            List<DeviceTypeMatch> byDeviceType,
            List<CombinationSupply> availableCombinations,
            StaffAvailabilityEstimate staff,
            boolean overallFullySatisfied) {}

    public record StaffAvailabilityEstimate(
            int requiredPilotStaff,
            int requiredSupportStaff,
            int requiredTotalStaff,
            int availableStaffCount,
            int matchedStaffCount,
            int shortageStaffCount,
            BigDecimal fulfillmentRatio,
            boolean fullySatisfied) {}

    public record DeviceTypeMatch(
            String deviceTypeCode,
            int requiredQuantity,
            int matchedQuantity,
            int shortageQuantity,
            BigDecimal fulfillmentRatio) {}

    public record CombinationSupply(
            List<String> deviceTypeCodes,
            int availableCount) {}
}
