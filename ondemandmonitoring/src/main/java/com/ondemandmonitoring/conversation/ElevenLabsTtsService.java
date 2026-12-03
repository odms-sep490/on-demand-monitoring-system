package com.ondemandmonitoring.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * ElevenLabs V14 Streaming Text-to-Speech integration for custom MiMi voice
 * ("MiMi" — Cute Southern Vietnamese).
 *
 * Features:
 * - True HTTP streaming via /v1/text-to-speech/{voice_id}/stream (eleven_flash_v2_5)
 * - LRU audio cache (512 entries) + in-flight request deduplication (credit saving)
 * - Speech sanitizer (strips Markdown, JSON, HTML, emoji, debug payloads)
 * - Non-retrying auth/quota circuit breaker (401/402/403/detected_unusual_activity/quota_exceeded)
 * - Credentials read strictly from backend env; never logged or exposed.
 */
@Service
public class ElevenLabsTtsService {

    private static final Logger log = LoggerFactory.getLogger(ElevenLabsTtsService.class);
    private static final int CACHE_MAX_ENTRIES = 512;
    private static final int MAX_SPEECH_CHARS = 600;
    private static final long CIRCUIT_BREAKER_MS = 60_000L;
    private static final String DEFAULT_BASE_URL = "https://api.elevenlabs.io/v1";

    private static final Pattern CODE_BLOCK_RE = Pattern.compile("```[\\s\\S]*?```");
    private static final Pattern INLINE_CODE_RE = Pattern.compile("`([^`]*)`");
    private static final Pattern MD_LINK_RE = Pattern.compile("\\[([^\\]]+)]\\([^)]*\\)");
    private static final Pattern HTML_TAG_RE = Pattern.compile("<[^>]+>");
    private static final Pattern MD_SYNTAX_RE = Pattern.compile("[*_~#>|]+");
    private static final Pattern EMOJI_RE = Pattern.compile("[\\p{So}\\p{Cs}]+");
    private static final Pattern WHITESPACE_RE = Pattern.compile("\\s+");

    public record SpeechAudio(
            byte[] bytes,
            String contentType,
            String provider,
            String modelId,
            boolean cacheHit,
            long latencyMs) {
    }

    public record StreamingSpeech(
            StreamingResponseBody body,
            String contentType,
            String provider,
            String modelId,
            boolean cacheHit,
            long ttfbMs) {
    }

    private final ObjectMapper json;
    private final HttpClient httpClient;
    private final String provider;
    private final String apiKey;
    private final String voiceId;
    private final String modelId;
    private final String baseUrl;
    private final double stability;
    private final double similarityBoost;
    private final double style;
    private final double speed;
    private final int timeoutSeconds;
    private final boolean fallbackToLocalWorker;

    private final Map<String, byte[]> lruCache = Collections.synchronizedMap(
            new LinkedHashMap<>(CACHE_MAX_ENTRIES + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > CACHE_MAX_ENTRIES;
                }
            });

    private final ConcurrentHashMap<String, CompletableFuture<SpeechAudio>> inFlight = new ConcurrentHashMap<>();
    private final AtomicLong liveApiCalls = new AtomicLong(0);
    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong charsSynthesized = new AtomicLong(0);

    private volatile long circuitOpenUntilMs = 0L;
    private volatile String circuitOpenReason = "";

    @Value("${ELEVENLABS_ENABLED:}")
    private String elevenLabsEnabled = "";

    public ElevenLabsTtsService(
            ObjectMapper json,
            @Value("${TTS_PROVIDER:local}") String provider,
            @Value("${ELEVENLABS_API_KEY:}") String apiKey,
            @Value("${ELEVENLABS_VOICE_ID:}") String voiceId,
            @Value("${ELEVENLABS_MODEL_ID:eleven_flash_v2_5}") String modelId,
            @Value("${ELEVENLABS_BASE_URL:" + DEFAULT_BASE_URL + "}") String baseUrl,
            @Value("${ELEVENLABS_STABILITY:0.35}") double stability,
            @Value("${ELEVENLABS_SIMILARITY_BOOST:0.85}") double similarityBoost,
            @Value("${ELEVENLABS_STYLE:0.0}") double style,
            @Value("${ELEVENLABS_SPEED:1.05}") double speed,
            @Value("${ELEVENLABS_TIMEOUT_SECONDS:20}") int timeoutSeconds,
            @Value("${TTS_FALLBACK_TO_LOCAL:false}") boolean fallbackToLocalWorker) {
        this.json = json;
        this.provider = provider == null ? "local" : provider.trim().toLowerCase();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.voiceId = voiceId == null ? "" : voiceId.trim();
        this.modelId = (modelId == null || modelId.isBlank()) ? "eleven_flash_v2_5" : modelId.trim();
        this.baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.trim().replaceAll("/+$", "");
        this.stability = clamp(stability, 0.0, 1.0);
        this.similarityBoost = clamp(similarityBoost, 0.0, 1.0);
        this.style = clamp(style, 0.0, 1.0);
        this.speed = clamp(speed, 0.7, 1.2);
        this.timeoutSeconds = Math.max(5, Math.min(60, timeoutSeconds));
        this.fallbackToLocalWorker = fallbackToLocalWorker;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public boolean isPrimaryProvider() {
        if (elevenLabsEnabled != null && !elevenLabsEnabled.isBlank()) {
            return Boolean.parseBoolean(elevenLabsEnabled.trim());
        }
        return "elevenlabs".equalsIgnoreCase(provider);
    }

    public boolean isFallbackToLocalEnabled() {
        return fallbackToLocalWorker;
    }

    public long getLiveApiCalls() {
        return liveApiCalls.get();
    }

    public long getCacheHits() {
        return cacheHits.get();
    }

    public long getCharsSynthesized() {
        return charsSynthesized.get();
    }

    public void resetCircuitBreaker() {
        circuitOpenUntilMs = 0L;
        circuitOpenReason = "";
    }

    /**
     * Strips Markdown, HTML, code blocks, JSON noise, and emojis so MiMi speaks naturally
     * and never wastes ElevenLabs credits reading formatting or debug content.
     */
    public static String sanitizeForSpeech(String rawText) {
        if (rawText == null) return "";
        String cleaned = CODE_BLOCK_RE.matcher(rawText).replaceAll(" ");
        cleaned = INLINE_CODE_RE.matcher(cleaned).replaceAll("$1");
        cleaned = MD_LINK_RE.matcher(cleaned).replaceAll("$1");
        cleaned = HTML_TAG_RE.matcher(cleaned).replaceAll(" ");
        cleaned = MD_SYNTAX_RE.matcher(cleaned).replaceAll("");
        cleaned = EMOJI_RE.matcher(cleaned).replaceAll(" ");
        cleaned = WHITESPACE_RE.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.length() > MAX_SPEECH_CHARS) {
            int cut = cleaned.lastIndexOf(' ', MAX_SPEECH_CHARS);
            cleaned = cleaned.substring(0, cut > 120 ? cut : MAX_SPEECH_CHARS).trim();
        }
        return cleaned;
    }

    /**
     * Buffered synthesis with LRU cache + in-flight deduplication (used by /speech).
     */
    public SpeechAudio synthesize(String rawText) {
        String text = validateAndPrepare(rawText);
        String cacheKey = buildCacheKey(text);

        byte[] cached = readCachedAudio(cacheKey);
        if (cached != null) {
            cacheHits.incrementAndGet();
            return new SpeechAudio(cached, "audio/mpeg", "elevenlabs", modelId, true, 0L);
        }

        checkCircuitBreaker();

        CompletableFuture<SpeechAudio> created = new CompletableFuture<>();
        CompletableFuture<SpeechAudio> existing = inFlight.putIfAbsent(cacheKey, created);
        if (existing != null) {
            try {
                return existing.join();
            } catch (CompletionException e) {
                if (e.getCause() instanceof ApiException apiEx) throw apiEx;
                throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Không thể tạo giọng đọc.");
            }
        }

        try {
            SpeechAudio result = fetchBufferedAudio(text, cacheKey);
            created.complete(result);
            return result;
        } catch (RuntimeException e) {
            created.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(cacheKey, created);
        }
    }

    /**
     * True HTTP streaming synthesis (used by /speech/stream).
     * Flushes audio chunks to client immediately as ElevenLabs streams them,
     * while tee-ing into LRU cache on completion so repeat utterances play in <5ms.
     */
    public StreamingSpeech synthesizeStream(String rawText) {
        String text = validateAndPrepare(rawText);
        String cacheKey = buildCacheKey(text);

        byte[] cached = readCachedAudio(cacheKey);
        if (cached != null) {
            cacheHits.incrementAndGet();
            StreamingResponseBody cachedBody = (OutputStream out) -> {
                out.write(cached);
                out.flush();
            };
            return new StreamingSpeech(cachedBody, "audio/mpeg", "elevenlabs", modelId, true, 0L);
        }

        checkCircuitBreaker();

        long started = System.nanoTime();
        try {
            HttpRequest request = buildTtsRequest(text);
            liveApiCalls.incrementAndGet();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            long ttfbMs = (System.nanoTime() - started) / 1_000_000L;

            if (response.statusCode() != 200) {
                byte[] errBytes;
                try (InputStream errIn = response.body()) {
                    errBytes = errIn != null ? errIn.readAllBytes() : new byte[0];
                }
                handleErrorResponse(response.statusCode(), errBytes, ttfbMs);
            }

            InputStream upstream = response.body();
            if (upstream == null) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs trả về luồng âm thanh rỗng.");
            }

            String ct = response.headers().firstValue("Content-Type").orElse("audio/mpeg");
            charsSynthesized.addAndGet(text.length());

            StreamingResponseBody streamBody = (OutputStream out) -> {
                ByteArrayOutputStream tee = new ByteArrayOutputStream(16_384);
                byte[] buffer = new byte[4096];
                boolean completed = false;
                try (InputStream in = upstream) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (read > 0) {
                            out.write(buffer, 0, read);
                            out.flush();
                            if (tee.size() < 4 * 1024 * 1024) {
                                tee.write(buffer, 0, read);
                            }
                        }
                    }
                    completed = true;
                } catch (IOException ioEx) {
                    log.debug("ElevenLabs stream closed early (client cancel or disconnect): {}", ioEx.getMessage());
                } finally {
                    if (completed && tee.size() >= 128) {
                        lruCache.put(cacheKey, tee.toByteArray());
                    }
                }
            };

            return new StreamingSpeech(streamBody, ct, "elevenlabs", modelId, false, ttfbMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Đã hủy yêu cầu giọng đọc.");
        } catch (ApiException e) {
            throw e;
        } catch (java.net.http.HttpTimeoutException e) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Quá thời gian phản hồi (" + timeoutSeconds + "s).");
        } catch (Exception e) {
            log.warn("ElevenLabs streaming TTS connection error: {}", e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Không thể kết nối dịch vụ giọng đọc (" + e.getClass().getSimpleName() + ").");
        }
    }

    private SpeechAudio fetchBufferedAudio(String text, String cacheKey) {
        long started = System.nanoTime();
        try {
            HttpRequest request = buildTtsRequest(text);
            liveApiCalls.incrementAndGet();
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

            if (response.statusCode() == 200) {
                byte[] audio = response.body();
                if (audio == null || audio.length < 128) {
                    throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs trả về dữ liệu âm thanh rỗng.");
                }
                charsSynthesized.addAndGet(text.length());
                writeCachedAudio(cacheKey, audio);
                String ct = response.headers().firstValue("Content-Type").orElse("audio/mpeg");
                return new SpeechAudio(audio, ct, "elevenlabs", modelId, false, elapsedMs);
            }

            handleErrorResponse(response.statusCode(), response.body(), elapsedMs);
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Dịch vụ giọng nói tạm thời không khả dụng.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Đã hủy yêu cầu giọng đọc.");
        } catch (ApiException e) {
            throw e;
        } catch (java.net.http.HttpTimeoutException e) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Quá thời gian phản hồi (" + timeoutSeconds + "s).");
        } catch (Exception e) {
            log.warn("ElevenLabs TTS connection error: {}", e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs: Không thể kết nối dịch vụ giọng đọc (" + e.getClass().getSimpleName() + ").");
        }
    }

    private String validateAndPrepare(String rawText) {
        String text = sanitizeForSpeech(rawText);
        if (text.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Nội dung giọng đọc không được để trống.");
        }
        if (apiKey.isBlank() || voiceId.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "ElevenLabs chưa cấu hình ELEVENLABS_API_KEY hoặc ELEVENLABS_VOICE_ID.");
        }
        return text;
    }

    String buildCacheKey(String text) {
        return modelId + "|" + voiceId + "|mp3_44100_128|"
                + String.format(java.util.Locale.ROOT, "%.2f|%.2f|%.2f|%.2f", stability, similarityBoost, style, speed)
                + "|" + text;
    }

    static boolean isValidAudioBytes(byte[] bytes) {
        if (bytes == null || bytes.length < 128) return false;
        // Valid MP3 (ID3 tag or MPEG frame sync 0xFF 0xE0+) or WAV (RIFF)
        boolean isId3 = bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3';
        boolean isMp3Sync = (bytes[0] & 0xFF) == 0xFF && ((bytes[1] & 0xE0) == 0xE0);
        boolean isWav = bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F';
        return isId3 || isMp3Sync || isWav;
    }

    private byte[] readCachedAudio(String cacheKey) {
        byte[] mem = lruCache.get(cacheKey);
        if (isValidAudioBytes(mem)) return mem;
        if (mem != null) lruCache.remove(cacheKey);
        try {
            java.nio.file.Path p = diskCachePath(cacheKey);
            if (java.nio.file.Files.exists(p)) {
                byte[] disk = java.nio.file.Files.readAllBytes(p);
                if (isValidAudioBytes(disk)) {
                    lruCache.put(cacheKey, disk);
                    return disk;
                }
                java.nio.file.Files.deleteIfExists(p);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void writeCachedAudio(String cacheKey, byte[] audio) {
        if (!isValidAudioBytes(audio)) return;
        lruCache.put(cacheKey, audio);
        try {
            java.nio.file.Path p = diskCachePath(cacheKey);
            java.nio.file.Files.createDirectories(p.getParent());
            java.nio.file.Files.write(p, audio);
        } catch (Exception ignored) {
        }
    }

    private java.nio.file.Path diskCachePath(String cacheKey) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        String hash = java.util.HexFormat.of().formatHex(md.digest(cacheKey.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return java.nio.file.Path.of(".ai-runtime", "tts-cache", "el-" + hash + ".mp3");
    }

    private void checkCircuitBreaker() {
        long now = System.currentTimeMillis();
        if (now < circuitOpenUntilMs && !circuitOpenReason.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, circuitOpenReason);
        }
    }

    private HttpRequest buildTtsRequest(String text) throws Exception {
        Map<String, Object> voiceSettings = new LinkedHashMap<>();
        voiceSettings.put("stability", stability);
        voiceSettings.put("similarity_boost", similarityBoost);
        voiceSettings.put("style", style);
        voiceSettings.put("speed", speed);
        voiceSettings.put("use_speaker_boost", false);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", text);
        payload.put("model_id", modelId);
        payload.put("voice_settings", voiceSettings);

        URI endpoint = URI.create(baseUrl + "/text-to-speech/" + voiceId
                + "/stream?output_format=mp3_44100_128&optimize_streaming_latency=3");
        return HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("xi-api-key", apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "audio/mpeg")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                .build();
    }

    private void handleErrorResponse(int status, byte[] body, long elapsedMs) {
        String errDetail = extractElevenLabsError(status, body);
        if (status == 401 || status == 402 || status == 403 || status == 404) {
            circuitOpenUntilMs = System.currentTimeMillis() + CIRCUIT_BREAKER_MS;
            circuitOpenReason = errDetail;
        }
        log.warn("ElevenLabs TTS failed status={} latencyMs={} detail={}", status, elapsedMs, errDetail);
        throw new ApiException(ErrorCode.INVALID_REQUEST, errDetail);
    }

    private String extractElevenLabsError(int status, byte[] body) {
        String code = "";
        String msg = "";
        try {
            if (body != null && body.length > 0) {
                JsonNode root = json.readTree(body);
                JsonNode detail = root.path("detail");
                if (detail.isObject()) {
                    code = detail.path("status").asText("");
                    msg = detail.path("message").asText("");
                } else if (detail.isTextual()) {
                    msg = detail.asText("");
                }
            }
        } catch (Exception ignored) {
            // fallback to status-based message
        }
        if ("detected_unusual_activity".equalsIgnoreCase(code)) {
            return "ElevenLabs (401 detected_unusual_activity): Tài khoản Free Tier đang bị khóa tạm thời (do VPN/proxy hoặc giới hạn gói). Vui lòng tắt VPN hoặc nâng cấp gói ElevenLabs.";
        }
        if ("missing_permissions".equalsIgnoreCase(code)) {
            return "ElevenLabs (401 missing_permissions): API Key thiếu quyền truy cập TTS. Vui lòng bật quyền text_to_speech.";
        }
        if ("quota_exceeded".equalsIgnoreCase(code) || status == 402 || status == 429) {
            return "ElevenLabs (" + status + " quota/rate_limit): Hết hạn mức credits hoặc vượt giới hạn tần suất gọi API.";
        }
        if (status == 404 || "voice_not_found".equalsIgnoreCase(code)) {
            return "ElevenLabs (404 voice_not_found): Voice ID không tồn tại hoặc không thuộc tài khoản hiện tại.";
        }
        if (status == 401 || status == 403) {
            return "ElevenLabs (" + status + "): Xác thực API Key hoặc quyền truy cập Voice ID thất bại.";
        }
        if (!msg.isBlank()) {
            return "ElevenLabs (" + status + "): " + msg.substring(0, Math.min(200, msg.length()));
        }
        return "ElevenLabs (" + status + "): Dịch vụ giọng nói tạm thời không khả dụng.";
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
