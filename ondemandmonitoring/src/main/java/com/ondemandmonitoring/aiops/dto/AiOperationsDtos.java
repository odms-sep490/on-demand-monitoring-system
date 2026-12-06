package com.ondemandmonitoring.aiops.dto;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class AiOperationsDtos {
    private AiOperationsDtos() {}

    public record AiModelView(
            String id,
            String code,
            String name,
            String version,
            String modelType,
            String capability,
            String source,
            String license,
            String checksumSha256,
            String runtime,
            String device,
            String endpoint,
            String modelSize,
            String status,
            boolean enabled,
            Map<String, Object> config,
            Instant lastEvaluatedAt,
            Instant updatedAt
    ) {}

    public record ServiceHealthView(
            String code,
            String name,
            String endpoint,
            String status,
            long latencyMs,
            String detail,
            List<String> loadedModels,
            Instant checkedAt
    ) {}

    public record SystemResourceView(
            double cpuUsagePercent,
            double memoryUsagePercent,
            long memoryUsedMb,
            long memoryTotalMb,
            long jvmHeapUsedMb,
            long jvmHeapMaxMb,
            int availableProcessors,
            String osName
    ) {}

    public record DailyVolumePoint(
            String day,
            long requests,
            long errors
    ) {}

    public record AiOverviewView(
            int totalModels,
            int activeModels,
            int degradedModels,
            long requestsToday,
            double successRatePercent,
            long p95LatencyMs,
            List<DailyVolumePoint> volumeSeries,
            List<AiModelView> models,
            SystemResourceView resources,
            Instant generatedAt
    ) {}

    public record TraceSpan(
            String name,
            long durationMs,
            String status,
            String versionId,
            String contentHash,
            Boolean staleCacheUsed
    ) {
        public TraceSpan(String name, long durationMs, String status) {
            this(name, durationMs, status, null, null, null);
        }
    }

    public record AiTraceView(
            String id,
            String traceId,
            String userId,
            String userRole,
            String modelCode,
            String modelVersion,
            String promptVersion,
            String feature,
            String resourceId,
            String inputRef,
            String outputRef,
            int durationMs,
            int httpStatus,
            String inferenceDevice,
            boolean fallbackUsed,
            String validationStatus,
            String securityDecision,
            String humanReviewStatus,
            List<TraceSpan> spans,
            Instant createdAt
    ) {}

    public record ToggleModelRequest(@NotNull Boolean enabled) {}

    public record UpdateModelConfigRequest(@NotNull Map<String, Object> config) {}

}
