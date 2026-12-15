package com.ondemandmonitoring.aiops.controller;

import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.AiModelView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.AiOverviewView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.AiTraceView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.ServiceHealthView;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.ToggleModelRequest;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.UpdateModelConfigRequest;
import com.ondemandmonitoring.aiops.service.IAiOperationsService;
import com.ondemandmonitoring.common.api.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/ai-ops")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AiOperationsController {

    private final IAiOperationsService aiOps;

    @GetMapping("/overview")
    public ApiResponse<AiOverviewView> overview() {
        return ApiResponse.ok(aiOps.getOverview());
    }

    @GetMapping("/models")
    public ApiResponse<List<AiModelView>> models() {
        return ApiResponse.ok(aiOps.listModels());
    }

    @PatchMapping("/models/{code}/toggle")
    public ApiResponse<AiModelView> toggleModel(
            @PathVariable String code,
            @Valid @RequestBody ToggleModelRequest request) {
        return ApiResponse.ok(aiOps.toggleModel(code, Boolean.TRUE.equals(request.enabled())));
    }

    @PatchMapping("/models/{code}/config")
    public ApiResponse<AiModelView> updateConfig(
            @PathVariable String code,
            @Valid @RequestBody UpdateModelConfigRequest request) {
        return ApiResponse.ok(aiOps.updateModelConfig(code, request.config()));
    }

    @PostMapping("/models/{code}/probe")
    public ApiResponse<ServiceHealthView> probeModel(@PathVariable String code) {
        return ApiResponse.ok(aiOps.probeModel(code));
    }

    @GetMapping("/traces")
    public ApiResponse<List<AiTraceView>> traces(@RequestParam(defaultValue = "80") int limit) {
        return ApiResponse.ok(aiOps.listTraces(limit));
    }

    @GetMapping("/traces/{traceId}")
    public ApiResponse<AiTraceView> trace(@PathVariable String traceId) {
        return ApiResponse.ok(aiOps.getTrace(traceId));
    }
}
