package com.ondemandmonitoring.aiops.config;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds default AI model registry records once on application startup.
 */
@Slf4j
@Component
@Order(50)
@RequiredArgsConstructor
public class AiModelSeedDataInitializer implements ApplicationRunner {

    private final JdbcTemplate db;

    @Value("${IMAGE_AI_URL:http://localhost:8000}")
    private String imageWorkerUrl;

    @Value("${DESCRIPTION_AI_URL:http://localhost:8002}")
    private String aiWorkerUrl;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String imgBase = normalizeBase(imageWorkerUrl, "http://localhost:8000");
        String workerBase = normalizeBase(aiWorkerUrl, "http://localhost:8002");

        List<Object[]> defaults = List.of(
                new Object[]{"mdl-checklist-vision", "checklist-image-vision", "Checklist Image Vision",
                        "v1", "COMPUTER_VISION", "Assess checklist image criteria", "Configured provider",
                        "Provider-specific", "deployment-managed", "Chat completions", "Provider",
                        "", "N/A", "{}"},
                new Object[]{
                        "mdl-imgqual",
                        "image-quality-worker",
                        "Image Quality Worker",
                        "v1.0",
                        "COMPUTER_VISION",
                        "Đánh giá chất lượng ảnh bàn giao",
                        "Internal CV Pipeline",
                        "Proprietary",
                        "local-pipeline",
                        "OpenCV / PyTorch",
                        "CPU",
                        imgBase + "/quality/ready",
                        "~180 MB",
                        "{\"blurThreshold\":100,\"timeoutSec\":30}"
                },
                new Object[]{
                        "mdl-qwen-order",
                        "odm-order-qwen-3b",
                        "ODM Order Qwen 3B",
                        "3b",
                        "LLM",
                        "Tư vấn đặt dịch vụ & Báo cáo giám sát AI",
                        "Ollama Registry",
                        "Apache-2.0",
                        "ollama-managed",
                        "Ollama",
                        "GPU/CPU",
                        workerBase + "/conversation/health",
                        "2.1 GB",
                        "{\"temperature\":0.0,\"timeoutSec\":120,\"maxTokens\":5000}"
                },
                new Object[]{
                        "mdl-qwen-asr",
                        "qwen3-asr",
                        "Qwen3-ASR",
                        "v1.0",
                        "ASR",
                        "Chuyển giọng nói đặt đơn thành văn bản",
                        "Hugging Face",
                        "Apache-2.0",
                        "local-cache",
                        "PyTorch",
                        "CPU/GPU",
                        workerBase + "/conversation/health",
                        "1.1 GB",
                        "{\"language\":\"vi\",\"timeoutSec\":45}"
                }
        );

        db.update("DELETE FROM ai_models WHERE code = 'resource_allocation_rule_engine' OR id = 'mdl-resource-allocation-rule-engine'");
        // ZeroTTS was retired: speech now goes through ElevenLabs / Edge TTS only.
        db.update("DELETE FROM ai_models WHERE code = 'zerotts' OR id = 'mdl-zerotts'");
        // Description AI (Qwen3 1.7B) was retired with the mission description assistant.
        db.update("DELETE FROM ai_models WHERE code = 'qwen3-description' OR id = 'mdl-qwen-desc'");
        // Open-CD change analysis was retired with the customer "AI phân tích thay đổi" feature.
        db.update("DELETE FROM ai_models WHERE code = 'open-cd-changer' OR id = 'mdl-opencd'");

        for (Object[] model : defaults) {
            db.update("""
                    INSERT INTO ai_models (
                        id, code, name, version, model_type, capability, source, license,
                        checksum_sha256, runtime, device, endpoint, model_size, status, enabled,
                        config_json, entity_version, created_at, updated_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'IDLE', true, ?::jsonb, 0, NOW(), NOW())
                    ON CONFLICT (code) DO NOTHING
                    """,
                    model[0], model[1], model[2], model[3], model[4], model[5], model[6],
                    model[7], model[8], model[9], model[10], model[11], model[12], model[13]
            );
        }

        log.debug("Verified default AI model registry seed ({} entries)", defaults.size());
    }

    private String normalizeBase(String url, String fallback) {
        String value = (url == null || url.isBlank()) ? fallback : url.trim();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
