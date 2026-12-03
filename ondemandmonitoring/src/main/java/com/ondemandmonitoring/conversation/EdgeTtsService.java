package com.ondemandmonitoring.conversation;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 100% FREE TTS provider for Benchmark, Testing & ElevenLabs Quota Fallback.
 * Order:
 *  1) Persistent Disk + In-Memory Audio Cache (0 ms, 0 network)
 *  2) Free Vietnamese Neural/Google TTS HTTP stream (MP3, no API key, no credit limit)
 *  3) Offline Local Windows SAPI WAV synthesis (works with zero internet)
 */
@Service
public class EdgeTtsService {

    private static final Logger log = LoggerFactory.getLogger(EdgeTtsService.class);
    private static final int CACHE_MAX = 512;

    private final String provider;
    private final boolean offlineOnly;
    private final HttpClient httpClient;
    private final Path diskCacheDir;

    @Value("${ELEVENLABS_ENABLED:}")
    private String elevenLabsEnabled = "";

    private final Map<String, byte[]> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > CACHE_MAX;
                }
            });

    public EdgeTtsService(
            @Value("${TTS_PROVIDER:elevenlabs}") String provider,
            @Value("${TTS_LOCAL_OFFLINE_ONLY:false}") boolean offlineOnly,
            @Value("${TTS_DISK_CACHE_DIR:.ai-runtime/tts-cache}") String cacheDir) {
        this.provider = provider == null ? "elevenlabs" : provider.trim().toLowerCase();
        this.offlineOnly = offlineOnly;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.diskCacheDir = Path.of(cacheDir);
        try {
            Files.createDirectories(this.diskCacheDir);
        } catch (Exception ignored) {
        }
    }

    public boolean isPrimaryProvider() {
        if (elevenLabsEnabled != null && !elevenLabsEnabled.isBlank()) {
            return !Boolean.parseBoolean(elevenLabsEnabled.trim());
        }
        return "local".equalsIgnoreCase(provider)
                || "free".equalsIgnoreCase(provider)
                || "edge".equalsIgnoreCase(provider);
    }

    public ElevenLabsTtsService.SpeechAudio synthesize(String rawText) {
        String clean = ElevenLabsTtsService.sanitizeForSpeech(rawText);
        if (clean.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Nội dung đọc trống.");
        }
        String key = sha256("free-vi|" + clean);
        byte[] memHit = cache.get(key);
        if (memHit != null && memHit.length > 0) {
            return new ElevenLabsTtsService.SpeechAudio(memHit, detectMime(memHit), "local_free_tts", "free-vi", true, 0L);
        }
        Path diskFile = diskCacheDir.resolve(key + ".audio");
        if (Files.exists(diskFile)) {
            try {
                byte[] diskBytes = Files.readAllBytes(diskFile);
                if (diskBytes.length > 0) {
                    cache.put(key, diskBytes);
                    return new ElevenLabsTtsService.SpeechAudio(diskBytes, detectMime(diskBytes), "local_free_tts", "free-vi", true, 1L);
                }
            } catch (Exception ignored) {
            }
        }

        long t0 = System.nanoTime();
        byte[] audio = offlineOnly ? null : tryGoogleFreeViMp3(clean);
        String mime = "audio/mpeg";
        String model = "google-vi-free";

        if (audio == null || audio.length < 128) {
            audio = tryLocalWindowsSapiWav(clean);
            mime = "audio/wav";
            model = "windows-sapi-local";
        }
        if (audio == null || audio.length == 0) {
            throw new ApiException(ErrorCode.AI_PROVIDER_UNAVAILABLE, "Không tạo được âm thanh bằng giọng miễn phí.");
        }

        long ms = Math.max(1L, (System.nanoTime() - t0) / 1_000_000L);
        cache.put(key, audio);
        try {
            Files.write(diskFile, audio);
        } catch (Exception ignored) {
        }
        log.info("Free TTS synthesized model={} bytes={} latencyMs={}", model, audio.length, ms);
        return new ElevenLabsTtsService.SpeechAudio(audio, mime, "local_free_tts", model, false, ms);
    }

    public ElevenLabsTtsService.StreamingSpeech synthesizeStream(String rawText) {
        ElevenLabsTtsService.SpeechAudio audio = synthesize(rawText);
        return new ElevenLabsTtsService.StreamingSpeech(
                out -> {
                    out.write(audio.bytes());
                    out.flush();
                },
                audio.contentType(),
                audio.provider(),
                audio.modelId(),
                audio.cacheHit(),
                audio.latencyMs());
    }

    private byte[] tryGoogleFreeViMp3(String text) {
        try {
            String clipped = text.length() > 180 ? text.substring(0, 180) : text;
            String q = URLEncoder.encode(clipped, StandardCharsets.UTF_8);
            URI uri = URI.create("https://translate.google.com/translate_tts?ie=UTF-8&tl=vi&client=tw-ob&q=" + q);
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", "Mozilla/5.0")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() == 200 && resp.body() != null && resp.body().length > 128) {
                return resp.body();
            }
        } catch (Exception e) {
            log.debug("Google Free TTS unavailable, falling back to local SAPI: {}", e.getMessage());
        }
        return null;
    }

    private byte[] tryLocalWindowsSapiWav(String text) {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("mimi-local-tts-", ".wav");
            String safeText = text.replace("'", " ").replace("\"", " ").replace("\n", " ");
            String ps = "Add-Type -AssemblyName System.Speech; "
                    + "$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
                    + "$s.Rate = 1; "
                    + "$s.SetOutputToWaveFile('" + tmp.toAbsolutePath().toString().replace("'", "''") + "'); "
                    + "$s.Speak('" + safeText + "'); "
                    + "$s.Dispose();";
            Process proc = new ProcessBuilder("powershell", "-NoProfile", "-Command", ps).start();
            boolean ok = proc.waitFor(8, TimeUnit.SECONDS);
            if (!ok) {
                proc.destroyForcibly();
                return null;
            }
            if (Files.exists(tmp) && Files.size(tmp) > 44) {
                return Files.readAllBytes(tmp);
            }
        } catch (Exception e) {
            log.warn("Local Windows SAPI TTS failed: {}", e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static String detectMime(byte[] bytes) {
        if (bytes.length >= 4 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F') {
            return "audio/wav";
        }
        return "audio/mpeg";
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
