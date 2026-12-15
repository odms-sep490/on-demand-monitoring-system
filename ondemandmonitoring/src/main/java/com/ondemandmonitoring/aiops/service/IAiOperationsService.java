package com.ondemandmonitoring.aiops.service;

import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.AiModelView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.AiOverviewView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.AiTraceView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.ServiceHealthView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.SystemResourceView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.TraceSpan;
import java.util.List;
import java.util.Map;

public interface IAiOperationsService {

    void ensureSchema();

    AiOverviewView getOverview();

    List<AiModelView> listModels();

    AiModelView toggleModel(String code, boolean enabled);

    AiModelView updateModelConfig(String code, Map<String, Object> config);

    ServiceHealthView probeModel(String code);

    SystemResourceView readSystemResources();

    List<AiTraceView> listTraces(int limit);

    AiTraceView getTrace(String traceId);

    void recordAudit(
            String modelCode,
            String feature,
            String resourceId,
            int durationMs,
            int httpStatus,
            String validationStatus,
            String securityDecision,
            boolean fallbackUsed,
            List<TraceSpan> spans
    );
}
