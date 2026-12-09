package com.ondemandmonitoring.ai.dto;

import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.DeviceTypeEstimate;
import java.util.List;

/** Structured output record parsed directly from Spring AI BeanOutputConverter. */
public record AiResourceEstimateDemand(
        List<DeviceTypeEstimate> devicesByType,
        String reason) {}
