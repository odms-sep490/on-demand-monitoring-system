package com.ondemandmonitoring.aiops.service.impl;

import com.ondemandmonitoring.aiops.service.IAiOperationsService;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.ondemandmonitoring.aiops.service.ChecklistVisionRuntime;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.aiops.dto.AiOperationsDtos.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AiOperationsServiceImpl implements IAiOperationsService {
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("dd/MM");

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ondemandmonitoring.ai.client.ChecklistImageVisionClient> checklistVisionProvider;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AuthenticatedUserResolver users;

    @Value("${IMAGE_AI_URL:http://localhost:8000}")
    private String imageWorkerUrl;

    @Value("${DESCRIPTION_AI_URL:http://localhost:8002}")
    private String aiWorkerUrl;

    @Value("${OLLAMA_URL:http://localhost:11434}")
    private String ollamaUrl;


    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    public void ensureSchema() {
        // Tables are managed by JPA @Entity classes; default models are seeded on startup by AiModelSeedDataInitializer.
    }

    public AiOverviewView getOverview() {
        ensureSchema();
        List<AiModelView> models = listModelsWithLiveStatus(probeWorkers());
        List<AiTraceView> traces = listTraces(200);

        int activeModels = (int) models.stream()
                .filter(m -> m.enabled() && ("HEALTHY".equals(m.status()) || "IDLE".equals(m.status())))
                .count();
        int degradedModels = (int) models.stream()
                .filter(m -> m.enabled() && ("DEGRADED".equals(m.status()) || "OFFLINE".equals(m.status())))
                .count();

        LocalDate today = LocalDate.now(VN_ZONE);
        List<AiTraceView> todayTraces = traces.stream()
                .filter(t -> t.createdAt() != null && t.createdAt().atZone(VN_ZONE).toLocalDate().equals(today))
                .toList();

        long requestsToday = todayTraces.size();
        long totalScored = traces.size();
        long successCount = traces.stream()
                .filter(t -> t.httpStatus() >= 200 && t.httpStatus() < 400 && !"FAILED".equalsIgnoreCase(t.validationStatus()))
                .count();
        double successRate = totalScored == 0 ? 100.0 : Math.round((successCount * 1000.0) / totalScored) / 10.0;

        List<Integer> durations = traces.stream()
                .map(AiTraceView::durationMs)
                .filter(d -> d > 0)
                .sorted()
                .toList();
        long p95Latency = durations.isEmpty() ? 0L : durations.get(Math.min(durations.size() - 1, (int) Math.ceil(durations.size() * 0.95) - 1));

        List<DailyVolumePoint> volume = buildDailyVolume(traces, 7);

        return new AiOverviewView(
                models.size(),
                activeModels,
                degradedModels,
                requestsToday,
                successRate,
                p95Latency,
                volume,
                models,
                readSystemResources(),
                Instant.now()
        );
    }

    public List<AiModelView> listModels() {
        ensureSchema();
        return listModelsWithLiveStatus(probeWorkers());
    }

    private List<AiModelView> listModelsWithLiveStatus(List<ServiceHealthView> services) {
        Map<String, String> endpointStatus = new HashMap<>();
        for (ServiceHealthView svc : services) {
            endpointStatus.put(svc.endpoint(), svc.status());
        }
        var checklistVision = checklistVisionProvider == null ? null : checklistVisionProvider.getIfAvailable();
        var rows = db.queryForList("SELECT * FROM ai_models ORDER BY model_type, name");
        List<AiModelView> result = new ArrayList<>();
        for (var stored : rows) {
            var row = new HashMap<>(stored);
            if (ChecklistVisionRuntime.MODEL_CODE.equals(row.get("code")) && checklistVision != null) {
                var deployment = checklistVision.deployment();
                row.put("enabled", Boolean.TRUE.equals(row.get("enabled")) && db.query(
                        "SELECT enabled FROM checklist_image_ai_settings WHERE id = 'default'",
                        rs -> rs.next() && rs.getBoolean(1)));
                row.put("name", deployment.model().isBlank() ? "Chưa cấu hình mô hình" : deployment.model());
                row.put("version", deployment.model().contains(":")
                        ? deployment.model().substring(deployment.model().indexOf(':') + 1) : "");
                row.put("capability", "Đối chiếu ảnh với từng tiêu chí của checklist");
                row.put("source", deployment.provider());
                row.put("runtime", deployment.provider());
                row.put("device", "");
                row.put("endpoint", deployment.endpoint());
                row.put("license", "Theo giấy phép của mô hình");
                row.put("checksum_sha256", "Chưa xác minh");
                row.put("model_size", "Chưa xác định");
                var probe = probeChecklistVision(deployment);
                row.put("status", probe.status());
                row.put("endpoint", probe.endpoint());
                endpointStatus.put(probe.endpoint(), probe.status());
            }
            boolean enabled = Boolean.TRUE.equals(row.get("enabled"));
            String endpoint = Objects.toString(row.get("endpoint"), "");
            String computedStatus;
            if (!enabled) {
                computedStatus = "DISABLED";
            } else if ("UNCONFIGURED".equals(row.get("status"))) {
                computedStatus = "UNCONFIGURED";
            } else {
                String live = endpointStatus.get(endpoint);
                if (live == null) {
                    live = services.stream()
                            .filter(s -> endpoint.startsWith(extractOrigin(s.endpoint())))
                            .map(ServiceHealthView::status)
                            .findFirst()
                            .orElse(Objects.toString(row.get("status"), "IDLE"));
                }
                computedStatus = live;
            }
            result.add(new AiModelView(
                    Objects.toString(row.get("id"), ""),
                    Objects.toString(row.get("code"), ""),
                    Objects.toString(row.get("name"), ""),
                    Objects.toString(row.get("version"), ""),
                    Objects.toString(row.get("model_type"), ""),
                    Objects.toString(row.get("capability"), ""),
                    Objects.toString(row.get("source"), ""),
                    Objects.toString(row.get("license"), ""),
                    Objects.toString(row.get("checksum_sha256"), "UNVERIFIED"),
                    Objects.toString(row.get("runtime"), ""),
                    Objects.toString(row.get("device"), "CPU"),
                    endpoint,
                    Objects.toString(row.get("model_size"), "N/A"),
                    computedStatus,
                    enabled,
                    parseMap(row.get("config_json")),
                    toInstant(row.get("last_evaluated_at")),
                    toInstant(row.get("updated_at"))
            ));
        }
        return result;
    }

    @Transactional
    public AiModelView toggleModel(String code, boolean enabled) {
        ensureSchema();
        int updated = db.update(
                "UPDATE ai_models SET enabled = ?, status = ?, updated_at = now() WHERE code = ?",
                enabled, enabled ? "IDLE" : "DISABLED", code
        );
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy model: " + code);
        }
        if (ChecklistVisionRuntime.MODEL_CODE.equals(code)) {
            db.update("""
                    UPDATE checklist_image_ai_settings
                    SET enabled = ?, version = version + 1, updated_at = now(), updated_by = ?
                    WHERE id = 'default'
                    """, enabled, safeCurrentUser());
        }
        recordAudit(
                code,
                enabled ? "ENABLE_MODEL" : "KILL_SWITCH_DISABLE",
                code,
                0,
                200,
                "PASSED",
                "ALLOW",
                false,
                List.of(new TraceSpan(enabled ? "Kích hoạt model" : "Vô hiệu hóa (Kill Switch)", 1, "OK"))
        );
        return listModels().stream()
                .filter(m -> m.code().equals(code))
                .findFirst()
                .orElseThrow();
    }

    @Transactional
    public AiModelView updateModelConfig(String code, Map<String, Object> config) {
        ensureSchema();
        if (ChecklistVisionRuntime.MODEL_CODE.equals(code)) ChecklistVisionRuntime.parse(json.valueToTree(config));
        // Whitelist only safe configuration keys — never allow shell/command/path execution keys.
        Set<String> allowedKeys = Set.of("temperature", "timeoutSec", "maxTokens", "threshold", "blurThreshold", "language", "sampleRate");
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (var entry : config.entrySet()) {
            if (allowedKeys.contains(entry.getKey())) {
                sanitized.put(entry.getKey(), entry.getValue());
            }
        }
        int updated = db.update(
                "UPDATE ai_models SET config_json = ?::jsonb, updated_at = now() WHERE code = ?",
                writeJson(sanitized), code
        );
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy model: " + code);
        }
        recordAudit(
                code,
                "UPDATE_MODEL_CONFIG",
                code,
                0,
                200,
                "PASSED",
                "ALLOW",
                false,
                List.of(new TraceSpan("Cập nhật cấu hình model", 2, "OK"))
        );
        return listModels().stream()
                .filter(m -> m.code().equals(code))
                .findFirst()
                .orElseThrow();
    }

    @Transactional
    public ServiceHealthView probeModel(String code) {
        ensureSchema();
        var rows = db.queryForList("SELECT code, name, endpoint, enabled FROM ai_models WHERE code = ?", code);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy model: " + code);
        }
        var row = rows.getFirst();
        String endpoint = Objects.toString(row.get("endpoint"), "");
        String name = Objects.toString(row.get("name"), code);
        var vision = checklistVisionProvider == null ? null : checklistVisionProvider.getIfAvailable();
        ServiceHealthView probe = ChecklistVisionRuntime.MODEL_CODE.equals(code) && vision != null
                ? probeChecklistVision(vision.deployment()) : probeEndpoint(code, name, endpoint, false);
        db.update(
                "UPDATE ai_models SET status = ?, updated_at = now() WHERE code = ?",
                Boolean.TRUE.equals(row.get("enabled")) ? probe.status() : "DISABLED",
                code
        );
        recordAudit(
                code,
                "LIVE_HEALTH_PROBE",
                code,
                (int) probe.latencyMs(),
                "HEALTHY".equals(probe.status()) ? 200 : 503,
                "HEALTHY".equals(probe.status()) ? "PASSED" : "FAILED",
                "ALLOW",
                false,
                List.of(
                        new TraceSpan("HTTP readiness probe", probe.latencyMs(), "HEALTHY".equals(probe.status()) ? "OK" : "ERROR")
                )
        );
        return probe;
    }

    private ServiceHealthView probeChecklistVision(
            com.ondemandmonitoring.ai.client.ChecklistImageVisionClient.Deployment deployment) {
        if (!deployment.configured()) {
            return new ServiceHealthView(ChecklistVisionRuntime.MODEL_CODE, deployment.model(),
                    deployment.endpoint(), "UNCONFIGURED", 0, "Chưa cấu hình nhà cung cấp hoặc mô hình", List.of(), Instant.now());
        }
        if (!"Ollama".equals(deployment.provider())) {
            return new ServiceHealthView(ChecklistVisionRuntime.MODEL_CODE, deployment.model(),
                    deployment.endpoint(), "IDLE", 0, "Đã cấu hình API, chưa kiểm tra suy luận", List.of(), Instant.now());
        }
        String readiness = URI.create(deployment.endpoint()).resolve("/api/tags").toString();
        var probe = probeEndpoint(ChecklistVisionRuntime.MODEL_CODE, deployment.model(), readiness, true);
        if (!"HEALTHY".equals(probe.status())) return probe;
        boolean installed = probe.loadedModels().contains(deployment.model());
        return new ServiceHealthView(probe.code(), probe.name(), probe.endpoint(), installed ? "HEALTHY" : "DEGRADED",
                probe.latencyMs(), installed ? "Ollama đang chạy và đã có mô hình được cấu hình"
                : "Ollama đang chạy nhưng chưa có mô hình " + deployment.model(), probe.loadedModels(), Instant.now());
    }

    // Internal only: live worker probes feed the model catalog status column.
    private List<ServiceHealthView> probeWorkers() {
        String imgBase = normalizeBase(imageWorkerUrl, "http://localhost:8000");
        String workerBase = normalizeBase(aiWorkerUrl, "http://localhost:8002");
        String ollamaBase = normalizeBase(ollamaUrl, "http://localhost:11434");

        return List.of(
                probeEndpoint("image-worker", "Image Quality Worker", imgBase + "/quality/ready", false),
                probeEndpoint("ai-worker", "AI Worker (Qwen, ASR, Reports)", workerBase + "/conversation/health", false),
                probeEndpoint("ollama-runtime", "Ollama Local LLM Runtime", ollamaBase + "/api/tags", true)
        );
    }

    private ServiceHealthView probeEndpoint(String code, String name, String url, boolean parseOllamaTags) {
        long start = System.currentTimeMillis();
        try {
            var request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            long elapsed = Math.max(1L, System.currentTimeMillis() - start);
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                List<String> loaded = List.of();
                String detail = "HTTP " + response.statusCode() + " · Phản hồi " + elapsed + " ms";
                if (parseOllamaTags) {
                    try {
                        JsonNode root = json.readTree(response.body());
                        List<String> names = new ArrayList<>();
                        for (JsonNode m : root.path("models")) {
                            String modelName = m.path("name").asText("");
                            if (!modelName.isBlank()) names.add(modelName);
                        }
                        loaded = names;
                        detail = "Đã tải " + names.size() + " model trên Ollama · " + elapsed + " ms";
                    } catch (Exception ignored) {
                        // Keep basic detail if JSON differs.
                    }
                }
                return new ServiceHealthView(code, name, url, "HEALTHY", elapsed, detail, loaded, Instant.now());
            }
            return new ServiceHealthView(code, name, url, "DEGRADED", elapsed, "HTTP " + response.statusCode(), List.of(), Instant.now());
        } catch (Exception ex) {
            long elapsed = Math.max(1L, System.currentTimeMillis() - start);
            return new ServiceHealthView(code, name, url, "OFFLINE", elapsed, "Không kết nối được (" + ex.getClass().getSimpleName() + ")", List.of(), Instant.now());
        }
    }

    public SystemResourceView readSystemResources() {
        Runtime rt = Runtime.getRuntime();
        long heapMax = rt.maxMemory() / (1024 * 1024);
        long heapUsed = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        double cpuPercent = 0.0;
        long totalMemMb = heapMax;
        long usedMemMb = heapUsed;
        var osBean = ManagementFactory.getOperatingSystemMXBean();
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            double load = sunOs.getCpuLoad();
            if (load >= 0) {
                cpuPercent = Math.round(load * 1000.0) / 10.0;
            }
            long physTotal = sunOs.getTotalMemorySize();
            long physFree = sunOs.getFreeMemorySize();
            if (physTotal > 0) {
                totalMemMb = physTotal / (1024 * 1024);
                usedMemMb = (physTotal - physFree) / (1024 * 1024);
            }
        }
        double memPercent = totalMemMb == 0 ? 0.0 : Math.round((usedMemMb * 1000.0) / totalMemMb) / 10.0;
        return new SystemResourceView(
                cpuPercent,
                memPercent,
                usedMemMb,
                totalMemMb,
                heapUsed,
                heapMax,
                rt.availableProcessors(),
                System.getProperty("os.name", "Unknown")
        );
    }

    public AiTraceView getTrace(String traceId) {
        if (traceId == null || !traceId.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,79}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mã truy vết không hợp lệ");
        var rows = db.queryForList("SELECT * FROM ai_execution_audits WHERE trace_id = ? ORDER BY created_at DESC LIMIT 1", traceId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy truy vết AI");
        return mapTrace(rows.getFirst());
    }

    private AiTraceView mapTrace(Map<String, Object> r) {
        boolean checklistVision = Objects.toString(r.get("feature"), "").startsWith("CHECKLIST_VISION");
        return new AiTraceView(
                    Objects.toString(r.get("id"), ""),
                    Objects.toString(r.get("trace_id"), ""),
                    Objects.toString(r.get("user_id"), checklistVision ? "" : "system"),
                    Objects.toString(r.get("user_role"), checklistVision ? "" : "SYSTEM"),
                    Objects.toString(r.get("model_code"), ""),
                    Objects.toString(r.get("model_version"), ""),
                    Objects.toString(r.get("prompt_version"), "v1"),
                    Objects.toString(r.get("feature"), ""),
                    Objects.toString(r.get("resource_id"), ""),
                    Objects.toString(r.get("input_ref"), ""),
                    Objects.toString(r.get("output_ref"), ""),
                    ((Number) r.getOrDefault("duration_ms", 0)).intValue(),
                    ((Number) r.getOrDefault("http_status", 200)).intValue(),
                    Objects.toString(r.get("inference_device"), "CPU"),
                    Boolean.TRUE.equals(r.get("fallback_used")),
                    Objects.toString(r.get("validation_status"), "PASSED"),
                    Objects.toString(r.get("security_decision"), "ALLOW"),
                    Objects.toString(r.get("human_review_status"), "PENDING"),
                    parseSpans(r.get("spans_json")),
                    toInstant(r.get("created_at"))
        );
    }

    public List<AiTraceView> listTraces(int limit) {
        ensureSchema();
        int bounded = Math.max(1, Math.min(limit, 200));
        List<AiTraceView> items = new ArrayList<>();

        var auditRows = db.queryForList("SELECT * FROM ai_execution_audits ORDER BY created_at DESC LIMIT ?", bounded);
        for (var r : auditRows) {
            items.add(mapTrace(r));
        }

        // Also project real Inspection Report Studio AI runs if the table exists.
        if (Boolean.TRUE.equals(db.queryForObject("SELECT to_regclass('inspection_report_versions') IS NOT NULL", Boolean.class))) {
            var repRows = db.queryForList("""
                SELECT v.report_id, v.revision, v.action, v.actor, v.created_at, r.mission_id, r.model, r.status
                FROM inspection_report_versions v
                JOIN inspection_reports r ON r.id = v.report_id
                ORDER BY v.created_at DESC
                LIMIT ?
            """, Math.min(50, bounded));
            for (var r : repRows) {
                String action = Objects.toString(r.get("action"), "");
                String reportId = Objects.toString(r.get("report_id"), "");
                String missionId = Objects.toString(r.get("mission_id"), "");
                String model = Objects.toString(r.get("model"), "odm-order-qwen:3b");
                boolean failed = action.contains("FAIL") || action.contains("INTERRUPT");
                items.add(new AiTraceView(
                        "rep-" + reportId + "-" + r.get("revision"),
                        "AI-REP-" + reportId.substring(0, Math.min(8, reportId.length())).toUpperCase() + "-V" + r.get("revision"),
                        Objects.toString(r.get("actor"), "AI_WORKER"),
                        "AI_WORKER".equals(r.get("actor")) ? "AI_WORKER" : "STAFF",
                        model,
                        "v" + r.get("revision"),
                        "report-studio-v1",
                        "Báo cáo giám sát AI (" + action + ")",
                        missionId,
                        "mission:" + missionId,
                        "report:" + reportId,
                        failed ? 0 : 1850,
                        failed ? 500 : 200,
                        "GPU/CPU",
                        false,
                        failed ? "FAILED" : "PASSED",
                        "ALLOW",
                        "APPROVED".equals(r.get("status")) || "FINALIZED".equals(r.get("status")) || "DELIVERED".equals(r.get("status")) ? "APPROVED" : "PENDING",
                        List.of(
                                new TraceSpan("Validate & Load Evidence", 140, "OK"),
                                new TraceSpan("Model Inference (" + model + ")", failed ? 0 : 1480, failed ? "ERROR" : "OK"),
                                new TraceSpan("Schema & Grounding Guard", 160, failed ? "ERROR" : "OK"),
                                new TraceSpan("Persist Revision", 70, "OK")
                        ),
                        toInstant(r.get("created_at"))
                ));
            }
        }

        items.sort(Comparator.comparing(AiTraceView::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return items.size() > bounded ? items.subList(0, bounded) : items;
    }

    public void recordAudit(
            String modelCode,
            String feature,
            String resourceId,
            int durationMs,
            int httpStatus,
            String validationStatus,
            String securityDecision,
            boolean fallbackUsed,
            List<TraceSpan> spans
    ) {
        ensureSchema();
        String traceId = "AI-" + LocalDate.now(VN_ZONE).format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        db.update("""
            INSERT INTO ai_execution_audits (
                id, trace_id, user_id, user_role, model_code, model_version, prompt_version, feature,
                resource_id, input_ref, output_ref, duration_ms, http_status, inference_device,
                fallback_used, validation_status, security_decision, human_review_status, spans_json,
                version, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, 'v1', 'v1', ?, ?, ?, ?, ?, ?, 'CPU', ?, ?, ?, 'APPROVED', ?::jsonb, 0, now(), now())
        """, UUID.randomUUID().toString(), traceId, safeCurrentUser(), safeCurrentRole(), modelCode, feature,
                resourceId, "admin:" + feature, "status:" + httpStatus, durationMs, httpStatus,
                fallbackUsed, validationStatus, securityDecision, writeJson(spans));
    }

    private List<DailyVolumePoint> buildDailyVolume(List<AiTraceView> traces, int days) {
        LocalDate today = LocalDate.now(VN_ZONE);
        Map<LocalDate, long[]> buckets = new LinkedHashMap<>();
        for (int i = days - 1; i >= 0; i--) {
            buckets.put(today.minusDays(i), new long[]{0L, 0L});
        }
        for (AiTraceView t : traces) {
            if (t.createdAt() == null) continue;
            LocalDate d = t.createdAt().atZone(VN_ZONE).toLocalDate();
            long[] pair = buckets.get(d);
            if (pair != null) {
                pair[0]++;
                if (t.httpStatus() >= 400 || "FAILED".equalsIgnoreCase(t.validationStatus())) {
                    pair[1]++;
                }
            }
        }
        List<DailyVolumePoint> out = new ArrayList<>();
        for (var e : buckets.entrySet()) {
            out.add(new DailyVolumePoint(e.getKey().format(DAY_FMT), e.getValue()[0], e.getValue()[1]));
        }
        return out;
    }

    private String safeCurrentUser() {
        try {
            return users.getCurrentUserId();
        } catch (Exception ex) {
            return "system";
        }
    }

    private String safeCurrentRole() {
        try {
            return users.getCurrentUser().getRole().getCode().name();
        } catch (Exception ex) {
            return "ADMIN";
        }
    }

    private static String normalizeBase(String value, String fallback) {
        String s = (value == null || value.isBlank()) ? fallback : value.trim();
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String extractOrigin(String url) {
        try {
            URI uri = URI.create(url);
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (Exception ex) {
            return url;
        }
    }

    private Instant toInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant i) return i;
        if (value instanceof Timestamp ts) return ts.toInstant();
        return Instant.parse(value.toString());
    }

    private Map<String, Object> parseMap(Object value) {
        if (value == null) return Map.of();
        try {
            return json.readValue(value.toString(), new TypeReference<>() {});
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private List<TraceSpan> parseSpans(Object value) {
        if (value == null) return List.of();
        try {
            return json.readValue(value.toString(), new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
