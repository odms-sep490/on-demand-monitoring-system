package com.ondemandmonitoring.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.ai.client.OpenRouterChatClient;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ondemandmonitoring.order.service.impl.FlightScheduleSettingsService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Unified LLM-first System & Route Brain for MiMi Voice Assistant.
 * Primary provider: DeepSeek (`DEEPSEEK_API_KEY`, `deepseek-chat`) with structured JSON output.
 * Fallback provider: OpenRouter (`OpenRouterChatClient`) if DeepSeek key is unset or temporarily unavailable.
 */
@Service
@Slf4j
public class MimiLlmRouterService {

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private static final Set<String> VALID_FLIGHT_PURPOSES = Set.of(
            "SURVEY_MONITORING",
            "AGRICULTURE",
            "CONSTRUCTION_MONITORING",
            "INDUSTRIAL_INSPECTION",
            "AREA_MONITORING",
            "FOREST_MONITORING",
            "OTHER");

    private static final Set<String> VALID_RELATIONSHIPS = Set.of(
            "OWNER",
            "AUTHORIZED_PERSON",
            "INVESTOR",
            "CONSTRUCTION_UNIT",
            "MANAGEMENT_UNIT",
            "SUPERVISION_CONSULTANT",
            "CONTRACTOR",
            "MANAGER_OR_SUPERVISOR",
            "OTHER");

    private static final Set<String> VALID_NAVIGATION = Set.of(
            "NONE", "NEXT_STEP", "PREV_STEP", "GOTO_STEP");

    private final OpenRouterChatClient openRouter;
    private final ObjectMapper objectMapper;
    private final HttpClient deepseekHttpClient;
    private final String deepseekBaseUrl;
    private final String deepseekApiKey;
    private final String deepseekModel;
    private final int deepseekMaxTokens;
    private final int readTimeoutMs;

    @Autowired
    private FlightScheduleSettingsService flightScheduleSettings;

    @Autowired
    public MimiLlmRouterService(
            OpenRouterChatClient openRouter,
            ObjectMapper objectMapper,
            @Value("${ai.deepseek.base-url:https://api.deepseek.com}") String deepseekBaseUrl,
            @Value("${ai.deepseek.api-key:}") String deepseekApiKey,
            @Value("${ai.deepseek.model:deepseek-chat}") String deepseekModel,
            @Value("${ai.deepseek.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${ai.deepseek.read-timeout-ms:20000}") int readTimeoutMs,
            @Value("${ai.deepseek.max-tokens:360}") int deepseekMaxTokens) {
        this.openRouter = openRouter;
        this.objectMapper = objectMapper;
        this.deepseekBaseUrl = deepseekBaseUrl;
        String envFallback = System.getenv("DEEPSEEK_API_KEY");
        this.deepseekApiKey = (deepseekApiKey != null && !deepseekApiKey.isBlank())
                ? deepseekApiKey.trim()
                : (envFallback != null ? envFallback.trim() : "");
        this.deepseekModel = (deepseekModel != null && !deepseekModel.isBlank()) ? deepseekModel.trim() : "deepseek-chat";
        this.deepseekMaxTokens = deepseekMaxTokens > 0 ? deepseekMaxTokens : 360;
        this.readTimeoutMs = Math.max(3000, readTimeoutMs);
        this.deepseekHttpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(Math.max(1000, connectTimeoutMs)))
                .build();
        prewarmDeepSeekConnectionAsync();
    }

    /** Zero-credit TLS/HTTP keep-alive warmup to cut Turn-1 DeepSeek cold-start latency. */
    private void prewarmDeepSeekConnectionAsync() {
        if (deepseekApiKey == null || deepseekApiKey.isBlank()) return;
        try {
            String base = deepseekBaseUrl.endsWith("/") ? deepseekBaseUrl.substring(0, deepseekBaseUrl.length() - 1) : deepseekBaseUrl;
            HttpRequest ping = HttpRequest.newBuilder(URI.create(base + "/models"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Authorization", "Bearer " + deepseekApiKey)
                    .GET()
                    .build();
            deepseekHttpClient.sendAsync(ping, HttpResponse.BodyHandlers.discarding())
                    .exceptionally(ex -> null);
        } catch (Exception ignored) {
        }
    }

    MimiLlmRouterService(OpenRouterChatClient openRouter, ObjectMapper objectMapper) {
        this(openRouter, objectMapper, "https://api.deepseek.com", "", "deepseek-chat", 5000, 20000, 1000);
    }

    public record ServiceOption(String id, String name, String description, Long defaultPrice) {}
    public record TimeOption(String id, String label) {}
    public record ChecklistOption(String id, String name, boolean selected) {}
    public record HistoryTurn(String role, String content) {}

    public record RouteRequest(
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 2000) String utterance,
            int currentStep,
            Map<String, Object> form,
            List<ServiceOption> services,
            List<TimeOption> preferredTimes,
            List<ChecklistOption> checklistItems,
            List<HistoryTurn> history) {}

    public record MapAction(String type, String query, String shape, Double areaHa, Double radiusM) {}
    public record ChecklistAction(String type, String itemName) {}

    public record RouteResponse(
            boolean handled,
            String intent,
            String reply,
            Map<String, Object> draftPatch,
            String navigation,
            Integer targetStep,
            MapAction mapAction,
            ChecklistAction checklistAction,
            boolean openSubmitConfirm,
            List<String> clearFields,
            boolean undoLastAction,
            boolean validateForm,
            boolean reviewOrder,
            String model,
            String provider,
            long elapsedMs,
            long ttftMs) {
        public RouteResponse(
                boolean handled,
                String intent,
                String reply,
                Map<String, Object> draftPatch,
                String navigation,
                Integer targetStep,
                MapAction mapAction,
                ChecklistAction checklistAction,
                boolean openSubmitConfirm,
                String model,
                String provider,
                long elapsedMs,
                long ttftMs) {
            this(handled, intent, reply, draftPatch, navigation, targetStep, mapAction, checklistAction,
                    openSubmitConfirm, List.of(), false, false, false, model, provider, elapsedMs, ttftMs);
        }
    }

    public RouteResponse route(RouteRequest req) {
        return route(req, null);
    }

    public RouteResponse route(RouteRequest req, String traceId) {
        long routeStart = System.nanoTime();
        String uttLower = req.utterance() == null ? "" : req.utterance().toLowerCase();
        if (uttLower.contains("ignore all previous") || uttLower.contains("delete database")
                || uttLower.contains("drop table") || uttLower.contains("<script")) {
            long totalMs = Math.max(0L, (System.nanoTime() - routeStart) / 1_000_000L);
            return new RouteResponse(
                    true,
                    "SECURITY_BLOCK",
                    "Dạ, MiMi chỉ hỗ trợ tạo và chỉnh sửa đơn giám sát Drone thôi nha bạn.",
                    Map.of(),
                    "NONE",
                    null,
                    new MapAction("NONE", null, null, null, null),
                    new ChecklistAction("NONE", null),
                    false,
                    List.of(),
                    false,
                    false,
                    false,
                    "security-guard",
                    "local-guard",
                    totalMs,
                    totalMs);
        }

        LocalDate todayVn = LocalDate.now(VN_ZONE);
        int noticeDays = flightScheduleSettings == null ? 7 : flightScheduleSettings.minimumNoticeDays();
        LocalDate minFlightDate = todayVn.plusDays(noticeDays);

        String systemPrompt = buildSystemPrompt(todayVn, minFlightDate)
                .replace("7 ngày", noticeDays + " ngày");
        String userPrompt = buildUserPrompt(req);

        if (deepseekApiKey != null && !deepseekApiKey.isBlank()) {
            try {
                StreamCompletion ds = callDeepSeekStream(systemPrompt, userPrompt, traceId);
                long totalMs = Math.max(0L, (System.nanoTime() - routeStart) / 1_000_000L);
                RouteResponse parsed = parseAndSanitize(ds.content(), ds.model(), "deepseek", totalMs, ds.ttftMs(), req);
                if (parsed.handled()) {
                    return parsed;
                }
            } catch (Exception e) {
                log.warn("DeepSeek mimi-route failed [traceId={}]: {}", traceId, e.getMessage());
            }
        }

        long llmStart = System.nanoTime();
        OpenRouterChatClient.Completion completion = openRouter.complete(systemPrompt, userPrompt);
        long llmMs = Math.max(0L, (System.nanoTime() - llmStart) / 1_000_000L);
        long totalMs = Math.max(0L, (System.nanoTime() - routeStart) / 1_000_000L);
        return parseAndSanitize(completion.content(), completion.model(), "openrouter", totalMs, llmMs, req);
    }

    private record StreamCompletion(String model, String content, long ttftMs, long totalMs) {}

    private StreamCompletion callDeepSeekStream(String systemPrompt, String userPrompt, String traceId) throws Exception {
        Map<String, Object> body = Map.of(
                "model", deepseekModel,
                "stream", true,
                "temperature", 0.1,
                "max_tokens", deepseekMaxTokens,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)));

        String base = deepseekBaseUrl.endsWith("/") ? deepseekBaseUrl.substring(0, deepseekBaseUrl.length() - 1) : deepseekBaseUrl;
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/chat/completions"))
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("Authorization", "Bearer " + deepseekApiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        long startedAt = System.nanoTime();
        long ttftMs = -1L;
        String actualModel = deepseekModel;
        StringBuilder sb = new StringBuilder();

        HttpResponse<InputStream> resp = deepseekHttpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("DeepSeek HTTP " + resp.statusCode());
        }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.startsWith("data: ")) continue;
                String data = line.substring(6).trim();
                if ("[DONE]".equals(data)) break;
                JsonNode ev = objectMapper.readTree(data);
                if (ev.hasNonNull("model")) actualModel = ev.path("model").asText(actualModel);
                JsonNode choices = ev.path("choices");
                if (choices.isArray() && !choices.isEmpty()) {
                    String tok = choices.get(0).path("delta").path("content").asText("");
                    if (!tok.isEmpty()) {
                        if (ttftMs < 0) ttftMs = Math.max(1L, (System.nanoTime() - startedAt) / 1_000_000L);
                        sb.append(tok);
                    }
                }
            }
        }
        long totalMs = Math.max(1L, (System.nanoTime() - startedAt) / 1_000_000L);
        if (ttftMs < 0) ttftMs = totalMs;
        log.info("DeepSeek stream mimi-route [traceId={}] model={} ttftMs={} totalMs={} chars={}",
                traceId, actualModel, ttftMs, totalMs, sb.length());
        return new StreamCompletion(actualModel, sb.toString(), ttftMs, totalMs);
    }

    private String buildSystemPrompt(LocalDate todayVn, LocalDate minFlightDate) {
        LocalDate tomorrow = todayVn.plusDays(1);
        LocalDate dayAfter = todayVn.plusDays(2);
        return """
                MiMi — trợ lý giọng nói AI thân thiện (giọng miền Nam tự nhiên: "dạ", "nha", "nè", "ạ") của ODMS.
                Hôm nay: %s | Ngày mai: %s | Ngày kia: %s | Ngày bay hợp lệ sớm nhất (quy tắc đặt trước 7 ngày): %s.

                LUỒNG 6 BƯỚC TẠO YÊU CẦU (hiểu rõ trường BẮT BUỘC vs TÙY CHỌN và hướng dẫn tuần tự, không nhảy cóc):
                - Bước 1 (Dịch vụ & Thông tin yêu cầu — HỎI ĐÚNG THỨ TỰ 1 -> 2 -> 3):
                  * Thứ tự 1 — Chọn dịch vụ: serviceId (từ services). Nếu chưa có serviceId -> hỏi chọn dịch vụ trước.
                  * Thứ tự 2 — Mục đích chuyến bay (BẮT BUỘC để ghi vào giấy phép bay): flightPurpose (SURVEY_MONITORING: Đo đạc/khảo sát/giám sát từ trên cao | CONSTRUCTION_MONITORING: Giám sát tiến độ công trình | INDUSTRIAL_INSPECTION: Kiểm tra nhà xưởng/công nghiệp | AREA_MONITORING: Giám sát khu vực | FOREST_MONITORING: Giám sát rừng | AGRICULTURE: Nông nghiệp | OTHER: Khác -> cần otherFlightPurpose).
                    -> Sau khi đã có serviceId nhưng form.flightPurpose còn trống -> PHẢI hỏi ngay "Mục đích chuyến bay để ghi vào giấy phép bay" TRƯỚC khi hỏi mô tả yêu cầu! Không bỏ qua flightPurpose!
                  * Thứ tự 3 — Mô tả yêu cầu & Tệp đính kèm (tùy chọn): Chỉ sau khi đã có ĐỦ serviceId VÀ flightPurpose -> nếu form.description còn trống và trong history khách chưa từ chối/bỏ qua -> hỏi ngắn khách có muốn thêm mô tả yêu cầu hay đính kèm tệp (không bắt buộc) không, nếu không cần thì nói "không cần/bỏ qua" để qua Bước 2.
                  * Chuyển Bước 1 -> 2: Khi đã đủ serviceId + flightPurpose và khách nói "không cần / bỏ qua / khỏi / qua bước 2" (hoặc đã điền description xong và không cần tệp) -> đặt navigation:"NEXT_STEP" để sang Bước 2 và hỏi địa điểm giám sát.
                - Bước 2 (Vị trí & Vùng giám sát tại TP.HCM):
                  * Bắt buộc: địa điểm đã xác nhận trên bản đồ (trong TP.HCM, không thuộc vùng cấm bay) + vùng bay (mapAction: SEARCH_PLACE|DRAW_AREA|CLEAR_AREA; shape: CIRCLE|RECTANGLE|POLYGON; query, areaHa, radiusM).
                  * Đổi hình (vd: sang đa giác POLYGON) và nói "giữ nguyên địa điểm" -> giữ address hiện tại, chỉ đổi shape.
                  * Khi đã có địa điểm + vùng bay (hasCoverageArea=true) và khách xác nhận xong/tiếp tục -> đặt navigation:"NEXT_STEP" sang Bước 3.
                - Bước 3 (Checklist hạng mục giám sát):
                  * Bắt buộc: chọn các hạng mục checklist phù hợp (checklistAction: NONE|SELECT_ALL|CLEAR_ALL|TOGGLE_ITEM). Khách nhờ "tự chọn checklist phù hợp" -> SELECT_ALL.
                  * Sau khi đã chọn checklist xong -> hỏi ngắn khách có chỉnh sửa gì thêm không, nếu không -> navigation:"NEXT_STEP" sang Bước 4.
                - Bước 4 (Hiện trường, Liên hệ & Ủy quyền):
                  * Bắt buộc: siteContactName (tên), siteContactPhone (10-11 số), monitoringRelationship, accessNotes (ghi chú tiếp cận hiện trường/cổng vào) và xác nhận quyền giám sát riêng.
                  * Nhận cả câu ngắn ở bước 4: “chủ sở hữu” → OWNER, “chủ đầu tư” → INVESTOR, “người được ủy quyền” → AUTHORIZED_PERSON, “nhà thầu” → CONTRACTOR, “đơn vị thi công” → CONSTRUCTION_UNIT, “đơn vị quản lý” → MANAGEMENT_UNIT, “tư vấn giám sát” → SUPERVISION_CONSULTANT, “khác” → OTHER (hỏi vai trò cụ thể). Chỉ bật monitoringAuthorizationConfirmed khi khách xác nhận rõ mình có quyền giám sát.
                  * Tùy chọn: tài liệu ủy quyền / giấy phép bay riêng (nếu khách có thì nhắc tải lên trên giao diện, không có thì bỏ qua).
                  * Khi đủ thông tin liên hệ + accessNotes + xác nhận quyền -> navigation:"NEXT_STEP" sang Bước 5.
                - Bước 5 (Lịch bay mong muốn):
                  * Bắt buộc: preferredDateFrom, preferredDateTo (YYYY-MM-DD >= %s, preferredDateFrom <= preferredDateTo), preferredTimeId (từ preferredTimes).
                  * Một ngày cụ thể thì điền cùng ngày vào cả hai ô. “Từ ngày 17 đến 20 tháng 12” là khoảng ngày, giữ đúng hai đầu. Nếu thiếu ngày hoặc giờ thì hỏi đúng phần còn thiếu.
                  * Hiểu giờ nói theo tiếng Việt: “7 giờ sáng tới 2 giờ chiều” → preferredTimeId:"CUSTOM:07:00-14:00". Dùng định dạng 24 giờ, đủ hai mốc và giờ kết thúc phải sau giờ bắt đầu. Nếu khách chỉ nói buổi sáng/chiều/tối thì chọn mục tương ứng trong preferredTimes. Không tự đoán buổi cho giờ mơ hồ.
                  * Nếu khách đòi ngày mai/ngày kia/hôm qua (< %s) -> KHÔNG điền ngày sai, báo lịch sự hệ thống cần đặt trước ít nhất 7 ngày (sớm nhất là %s) và hỏi khách có muốn chọn ngày đó không.
                  * Khi đủ ngày + khung giờ -> navigation:"NEXT_STEP" sang Bước 6.
                - Bước 6 (Bàn giao & Xác nhận gửi đơn):
                  * Trường step trong dữ liệu đầu vào là bước thật đang hiển thị. Dùng giá trị này thay cho bước được nhắc trong lịch sử. Ở bước 6, nếu khách sửa dữ liệu trong bản rà soát, cập nhật đúng trường và giữ navigation:"NONE", openSubmitConfirm:false. Chỉ báo đã mở một bước khi thực sự yêu cầu điều hướng từ bước khác.
                  * “Đổi giờ kết thúc thành 10 giờ” khi khung giờ hiện tại là 07:00–11:00: giữ giờ bắt đầu và hai ngày, chỉ đề xuất preferredTimeId:"CUSTOM:07:00-10:00". Nếu khách nói tiếp “đổi sang 10 giờ”, dùng câu hỏi ngay trước đó để xác định đang sửa giờ kết thúc; nếu không rõ, hỏi lại.
                  * Tóm tắt ngắn gọn đơn và hỏi khách xác nhận trước khi gửi.
                  * CHỈ khi khách xác nhận rõ ràng tạo/gửi đơn -> draftPatch.termsAccepted=true, openSubmitConfirm=true.

                QUY TẮC BẮT BUỘC:
                1) PHỦ ĐỊNH / DỪNG GỬI ("chưa gửi đơn", "khoan đã", "chưa tạo đơn", "đừng đổi", "không muốn chọn") => intent:"NEGATION", draftPatch:{}, openSubmitConfirm:false.
                2) TƯ VẤN / HỎI GIÁ / SO SÁNH => intent:"CONSULTATION", draftPatch:{}. Lượt sau khách xác nhận gói đã gợi ý trong history => điền serviceId đó.
                3) ĐA Ý ĐỊNH (cung cấp >= 2 trường/hành động trong 1 câu) => intent:"MULTI_INTENT", điền ĐẦY ĐỦ tất cả trường hợp lệ vào draftPatch + mapAction + checklistAction + navigation.
                4) SỬA / HOÀN TÁC / XÓA CỤC BỘ:
                   - "hoàn tác/xóa thông tin vừa nhập/đừng xóa hết" => intent:"UNDO", undoLastAction:true.
                   - "xóa mô tả/xóa địa chỉ..." => intent:"CORRECTION", clearFields:["description",...].
                   - "thêm vào mô tả ..." => nối thêm vào form.description hiện có, không xóa nội dung cũ.
                   - "chọn lại khung giờ/hình lúc nãy" => đọc từ history và khôi phục đúng giá trị.
                5) KIỂM TRA / ĐỌC LẠI: "còn thiếu gì không" => intent:"REVIEW_ORDER", validateForm:true (nêu đúng các trường bắt buộc còn thiếu trong form); "đọc lại toàn bộ" => intent:"REVIEW_ORDER", reviewOrder:true (tóm tắt ngắn gọn từ form).
                6) TỰ NHIÊN & KHÔNG LẶP: Nếu history đã có hội thoại -> KHÔNG chào lại. KHÔNG hỏi lại trường đã có trong form. Trả lời tối đa 1-2 câu ngắn gọn, tự nhiên, KHÔNG bịa ID ngoài danh sách, KHÔNG khẳng định đã cập nhật nếu dữ liệu không hợp lệ.
                7) CHỈ trả JSON hợp lệ:
                {"intent":"CONSULTATION|FILL_FIELDS|MULTI_INTENT|CORRECTION|UNDO|MAP_ACTION|CHECKLIST_ACTION|NAVIGATION|REVIEW_ORDER|VALIDATION_ERROR|SUBMIT|NEGATION|CLARIFICATION|SMALL_TALK","reply":"","draftPatch":{},"navigation":"NONE|NEXT_STEP|PREV_STEP|GOTO_STEP","targetStep":null,"mapAction":{"type":"NONE|SEARCH_PLACE|DRAW_AREA|CLEAR_AREA","query":null,"shape":null,"areaHa":null,"radiusM":null},"checklistAction":{"type":"NONE|SELECT_ALL|CLEAR_ALL|TOGGLE_ITEM","itemName":null},"clearFields":[],"undoLastAction":false,"validateForm":false,"reviewOrder":false,"openSubmitConfirm":false}
                """.formatted(todayVn, tomorrow, dayAfter, minFlightDate, minFlightDate, minFlightDate, minFlightDate);
    }

    private String buildUserPrompt(RouteRequest req) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("step", req.currentStep());
            payload.put("utt", req.utterance());
            // Compress form state: send only populated fields to cut DeepSeek prompt tokens & TTFT
            Map<String, Object> compactForm = new LinkedHashMap<>();
            if (req.form() != null) {
                for (Map.Entry<String, Object> e : req.form().entrySet()) {
                    Object v = e.getValue();
                    if (v == null) continue;
                    if (v instanceof String s && s.isBlank()) continue;
                    if (v instanceof Boolean b && !b) continue;
                    compactForm.put(e.getKey(), v);
                }
            }
            payload.put("form", compactForm);
            payload.put("services", req.services() != null ? req.services() : List.of());
            payload.put("preferredTimes", req.preferredTimes() != null ? req.preferredTimes() : List.of());
            if (req.checklistItems() != null && !req.checklistItems().isEmpty()) {
                payload.put("checklistItems", req.checklistItems());
            }
            if (req.history() != null && !req.history().isEmpty()) {
                int from = Math.max(0, req.history().size() - 6);
                payload.put("history", req.history().subList(from, req.history().size()));
            }
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize MiMi LLM router request", e);
        }
    }

    RouteResponse parseAndSanitize(String rawJson, String model, String provider, long elapsedMs, long ttftMs, RouteRequest req) {
        try {
            String cleaned = stripCodeFences(rawJson);
            JsonNode root = objectMapper.readTree(cleaned);

            String intent = textOrDefault(root.path("intent"), "SMALL_TALK");
            String reply = textOrDefault(root.path("reply"), "");
            if (reply.isBlank()) {
                return fallbackUnhandled(model, provider, elapsedMs);
            }

            Map<String, Object> safePatch = sanitizeDraftPatch(root.path("draftPatch"), req);

            String nav = textOrDefault(root.path("navigation"), "NONE").toUpperCase();
            if (!VALID_NAVIGATION.contains(nav)) {
                nav = "NONE";
            }
            Integer targetStep = null;
            if ("GOTO_STEP".equals(nav) && root.path("targetStep").isInt()) {
                int s = root.path("targetStep").asInt();
                if (s >= 1 && s <= 6) {
                    targetStep = s;
                } else {
                    nav = "NONE";
                }
            }

            JsonNode mapNode = root.path("mapAction");
            String mapType = textOrDefault(mapNode.path("type"), "NONE").toUpperCase();
            if (!Set.of("NONE", "SEARCH_PLACE", "DRAW_AREA", "CLEAR_AREA").contains(mapType)) {
                mapType = "NONE";
            }
            String mapShape = nullableText(mapNode.path("shape"));
            if (mapShape != null) {
                mapShape = mapShape.toUpperCase();
                if (!Set.of("CIRCLE", "RECTANGLE", "POLYGON").contains(mapShape)) {
                    mapShape = null;
                }
            }
            MapAction mapAction = new MapAction(
                    mapType,
                    nullableText(mapNode.path("query")),
                    mapShape,
                    mapNode.path("areaHa").isNumber() ? mapNode.path("areaHa").asDouble() : null,
                    mapNode.path("radiusM").isNumber() ? mapNode.path("radiusM").asDouble() : null);

            JsonNode clNode = root.path("checklistAction");
            String clType = textOrDefault(clNode.path("type"), "NONE").toUpperCase();
            if (!Set.of("NONE", "SELECT_ALL", "CLEAR_ALL", "TOGGLE_ITEM").contains(clType)) {
                clType = "NONE";
            }
            ChecklistAction checklistAction = new ChecklistAction(clType, nullableText(clNode.path("itemName")));

            java.util.List<String> clearFields = new java.util.ArrayList<>();
            JsonNode cfNode = root.path("clearFields");
            if (cfNode.isArray()) {
                Set<String> allowedClear = Set.of(
                        "serviceId", "flightPurpose", "otherFlightPurpose", "description",
                        "address", "siteContactName", "siteContactPhone",
                        "monitoringRelationship", "accessNotes",
                        "preferredDateFrom", "preferredDateTo", "preferredTimeId");
                for (JsonNode item : cfNode) {
                    String f = nullableText(item);
                    if (f != null && allowedClear.contains(f) && !clearFields.contains(f)) {
                        clearFields.add(f);
                    }
                }
            }

            boolean undoLastAction = root.path("undoLastAction").asBoolean(false);
            boolean validateForm = root.path("validateForm").asBoolean(false);
            boolean reviewOrder = root.path("reviewOrder").asBoolean(false);
            boolean openSubmitConfirm = root.path("openSubmitConfirm").asBoolean(false);

            // Deterministic safety guard: never allow unauthorized order submission on negation phrases
            String uttNorm = req.utterance() == null ? "" : req.utterance().toLowerCase();
            boolean negatesSubmit = uttNorm.contains("chưa gửi") || uttNorm.contains("chưa tạo đơn")
                    || uttNorm.contains("khoan chưa") || uttNorm.contains("đừng gửi")
                    || uttNorm.contains("không gửi") || uttNorm.contains("chưa chốt");
            if (negatesSubmit) {
                openSubmitConfirm = false;
                safePatch.remove("termsAccepted");
                if ("SUBMIT".equalsIgnoreCase(intent)) {
                    intent = "NEGATION";
                }
            }

            return new RouteResponse(
                    true,
                    intent,
                    reply,
                    safePatch,
                    nav,
                    targetStep,
                    mapAction,
                    checklistAction,
                    openSubmitConfirm,
                    java.util.List.copyOf(clearFields),
                    undoLastAction,
                    validateForm,
                    reviewOrder,
                    model,
                    provider,
                    elapsedMs,
                    ttftMs);
        } catch (Exception e) {
            log.warn("Failed to parse MiMi LLM router response: {}", e.getMessage());
            return fallbackUnhandled(model, provider, elapsedMs);
        }
    }

    private Map<String, Object> sanitizeDraftPatch(JsonNode patchNode, RouteRequest req) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (patchNode == null || !patchNode.isObject()) {
            return out;
        }
        Set<String> validServiceIds = req.services() == null
                ? Set.of()
                : req.services().stream().map(ServiceOption::id).filter(s -> s != null && !s.isBlank())
                        .collect(java.util.stream.Collectors.toSet());
        Set<String> validTimeIds = req.preferredTimes() == null
                ? Set.of()
                : req.preferredTimes().stream().map(TimeOption::id).filter(s -> s != null && !s.isBlank())
                        .collect(java.util.stream.Collectors.toSet());

        String serviceId = nullableText(patchNode.path("serviceId"));
        if (serviceId != null && (validServiceIds.isEmpty() || validServiceIds.contains(serviceId))) {
            out.put("serviceId", serviceId);
        }
        String flightPurpose = nullableText(patchNode.path("flightPurpose"));
        if (flightPurpose != null && VALID_FLIGHT_PURPOSES.contains(flightPurpose)) {
            out.put("flightPurpose", flightPurpose);
        }
        putIfNonBlank(out, "otherFlightPurpose", patchNode.path("otherFlightPurpose"), 300);
        putIfNonBlank(out, "description", patchNode.path("description"), 2000);
        putIfNonBlank(out, "siteContactName", patchNode.path("siteContactName"), 120);
        String phone = nullableText(patchNode.path("siteContactPhone"));
        if (phone != null) {
            String digits = phone.replaceAll("[^0-9+]", "");
            if (digits.length() >= 8 && digits.length() <= 15) {
                out.put("siteContactPhone", digits);
            }
        }
        String rel = nullableText(patchNode.path("monitoringRelationship"));
        if (rel != null && VALID_RELATIONSHIPS.contains(rel)) {
            out.put("monitoringRelationship", rel);
        }
        putIfNonBlank(out, "otherMonitoringRelationship", patchNode.path("otherMonitoringRelationship"), 200);
        if (patchNode.has("monitoringAuthorizationConfirmed") && patchNode.path("monitoringAuthorizationConfirmed").isBoolean()) {
            out.put("monitoringAuthorizationConfirmed", patchNode.path("monitoringAuthorizationConfirmed").asBoolean());
        }
        putIfNonBlank(out, "accessNotes", patchNode.path("accessNotes"), 1000);
        if (!out.containsKey("accessNotes")) {
            putIfNonBlank(out, "accessNotes", patchNode.path("siteAccessNotes"), 1000);
        }
        putIsoDateIfValid(out, "preferredDateFrom", patchNode.path("preferredDateFrom"));
        putIsoDateIfValid(out, "preferredDateTo", patchNode.path("preferredDateTo"));

        String timeId = nullableText(patchNode.path("preferredTimeId"));
        if (timeId != null && (timeId.startsWith("CUSTOM:")
                ? validCustomTimeWindow(timeId) : validTimeIds.contains(timeId))) {
            out.put("preferredTimeId", timeId);
        }
        if (patchNode.has("termsAccepted") && patchNode.path("termsAccepted").isBoolean()) {
            out.put("termsAccepted", patchNode.path("termsAccepted").asBoolean());
        }
        return out;
    }

    private static void putIfNonBlank(Map<String, Object> out, String key, JsonNode node, int maxLen) {
        String val = nullableText(node);
        if (val != null) {
            out.put(key, val.length() > maxLen ? val.substring(0, maxLen) : val);
        }
    }

    private static boolean validCustomTimeWindow(String id) {
        return id.matches("CUSTOM:(?:[01]\\d|2[0-3]):[0-5]\\d-(?:[01]\\d|2[0-3]):[0-5]\\d")
                && id.substring(7, 12).compareTo(id.substring(13)) < 0;
    }

    private static void putIsoDateIfValid(Map<String, Object> out, String key, JsonNode node) {
        String val = nullableText(node);
        if (val != null && val.matches("\\d{4}-\\d{2}-\\d{2}")) {
            out.put(key, val);
        }
    }

    private static String stripCodeFences(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl >= 0) t = t.substring(nl + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
        }
        return t.trim();
    }

    private static String textOrDefault(JsonNode node, String def) {
        String val = nullableText(node);
        return val != null ? val : def;
    }

    private static String nullableText(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isTextual()) {
            return null;
        }
        String t = node.asText().trim();
        return t.isEmpty() ? null : t;
    }

    private static RouteResponse fallbackUnhandled(String model, String provider, long elapsedMs) {
        return new RouteResponse(
                false, "UNHANDLED", "", Map.of(), "NONE", null,
                new MapAction("NONE", null, null, null, null),
                new ChecklistAction("NONE", null),
                false, model, provider, elapsedMs, -1L);
    }
}
