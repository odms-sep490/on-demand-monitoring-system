package com.ondemandmonitoring.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.ApiException;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElevenLabsTtsServiceTest {

    private HttpServer server;
    private String baseUrl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger requestCount = new AtomicInteger(0);
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastApiKeyHeader = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private volatile int responseStatus = 200;
    private volatile byte[] responseBody = new byte[256];
    private volatile String responseContentType = "audio/mpeg";

    @BeforeEach
    void setUp() throws IOException {
        responseBody = new byte[256];
        responseBody[0] = 'I';
        responseBody[1] = 'D';
        responseBody[2] = '3';
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestCount.incrementAndGet();
            lastPath.set(exchange.getRequestURI().toString());
            lastApiKeyHeader.set(exchange.getRequestHeaders().getFirst("xi-api-key"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().add("Content-Type", responseContentType);
            exchange.sendResponseHeaders(responseStatus, responseBody.length);
            try (var os = exchange.getResponseBody()) {
                os.write(responseBody);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void synthesizesWithExactMiMiVoiceSettingsAndCachesRepeatedPhrases() throws Exception {
        ElevenLabsTtsService service = new ElevenLabsTtsService(
                mapper, "elevenlabs", "sk_test_secret_never_leak", "voice_mimi_123",
                "eleven_flash_v2_5", baseUrl, 0.40, 0.85, 0.20, 1.05, 15, false);

        assertThat(service.isPrimaryProvider()).isTrue();
        String uniquePhrase = "Xin chào, MiMi sẵn sàng hỗ trợ bạn " + System.nanoTime() + ".";
        var first = service.synthesize(uniquePhrase);
        assertThat(first.provider()).isEqualTo("elevenlabs");
        assertThat(first.modelId()).isEqualTo("eleven_flash_v2_5");
        assertThat(first.contentType()).contains("audio/mpeg");
        assertThat(first.cacheHit()).isFalse();
        assertThat(first.bytes()).hasSize(256);
        assertThat(lastPath.get()).isEqualTo("/text-to-speech/voice_mimi_123/stream?output_format=mp3_44100_128&optimize_streaming_latency=3");
        assertThat(lastApiKeyHeader.get()).isEqualTo("sk_test_secret_never_leak");

        JsonNode sent = mapper.readTree(lastBody.get());
        assertThat(sent.path("model_id").asText()).isEqualTo("eleven_flash_v2_5");
        assertThat(sent.path("voice_settings").path("stability").asDouble()).isEqualTo(0.40);
        assertThat(sent.path("voice_settings").path("similarity_boost").asDouble()).isEqualTo(0.85);
        assertThat(sent.path("voice_settings").path("style").asDouble()).isEqualTo(0.20);
        assertThat(sent.path("voice_settings").path("speed").asDouble()).isEqualTo(1.05);

        // Second identical phrase must hit LRU cache (0 extra ElevenLabs API credits)
        var second = service.synthesize("  " + uniquePhrase + " ");
        assertThat(second.cacheHit()).isTrue();
        assertThat(requestCount.get()).isEqualTo(1);
        assertThat(service.getCacheHits()).isEqualTo(1);
    }

    @Test
    void streamsAudioImmediatelyAndPopulatesCacheOnCompletion() throws Exception {
        ElevenLabsTtsService service = new ElevenLabsTtsService(
                mapper, "elevenlabs", "sk_test_secret_never_leak", "voice_mimi_123",
                "eleven_flash_v2_5", baseUrl, 0.40, 0.85, 0.20, 1.05, 15, false);

        String uniqueStream = "Dạ, MiMi nghe nè " + System.nanoTime() + "!";
        var stream1 = service.synthesizeStream(uniqueStream);
        assertThat(stream1.cacheHit()).isFalse();
        assertThat(stream1.provider()).isEqualTo("elevenlabs");
        ByteArrayOutputStream out1 = new ByteArrayOutputStream();
        stream1.body().writeTo(out1);
        assertThat(out1.toByteArray()).hasSize(256);
        assertThat(requestCount.get()).isEqualTo(1);

        // Second call streams directly from LRU cache with 0 ElevenLabs calls
        var stream2 = service.synthesizeStream(uniqueStream);
        assertThat(stream2.cacheHit()).isTrue();
        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        stream2.body().writeTo(out2);
        assertThat(out2.toByteArray()).hasSize(256);
        assertThat(requestCount.get()).isEqualTo(1);
    }

    @Test
    void sanitizesMarkdownHtmlCodeAndEmojiBeforeSynthesis() {
        String cleaned = ElevenLabsTtsService.sanitizeForSpeech(
                "**Dạ**, MiMi chọn `DJI Mavic 3` nha! <br/> [Xem chi tiết](https://example.com) ```json {\"a\":1} ``` 🚁✨");
        assertThat(cleaned).isEqualTo("Dạ, MiMi chọn DJI Mavic 3 nha! Xem chi tiết");
    }

    @Test
    void handlesAuthQuotaInvalidVoiceErrorsAndOpensCircuitBreakerOnAuthFailure() {
        responseStatus = 401;
        responseContentType = "application/json";
        responseBody = "{\"detail\":{\"status\":\"detected_unusual_activity\",\"message\":\"Free Tier disabled\"}}"
                .getBytes(StandardCharsets.UTF_8);

        ElevenLabsTtsService service = new ElevenLabsTtsService(
                mapper, "elevenlabs", "sk_test_secret_never_leak", "voice_mimi_123",
                "eleven_flash_v2_5", baseUrl, 0.40, 0.85, 0.20, 1.05, 15, false);

        assertThatThrownBy(() -> service.synthesize("Kiểm tra drone DJI"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("ElevenLabs")
                .hasMessageContaining("detected_unusual_activity")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("sk_test_secret_never_leak"));
        assertThat(requestCount.get()).isEqualTo(1);

        // Circuit breaker prevents hammering ElevenLabs after 401
        assertThatThrownBy(() -> service.synthesize("Câu khác"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("detected_unusual_activity");
        assertThat(requestCount.get()).isEqualTo(1);

        // Reset circuit breaker to test 404 invalid Voice ID
        service.resetCircuitBreaker();
        responseStatus = 404;
        responseBody = "{\"detail\":{\"status\":\"voice_not_found\",\"message\":\"Voice not found\"}}"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.synthesize("Kiểm tra giọng"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("404")
                .hasMessageContaining("Voice ID");

        // Reset circuit breaker to test 429 quota exceeded
        service.resetCircuitBreaker();
        responseStatus = 429;
        responseBody = "{\"detail\":{\"status\":\"quota_exceeded\",\"message\":\"Out of credits\"}}"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.synthesize("Kiểm tra hạn mức"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("429")
                .hasMessageContaining("quota");
    }
}
