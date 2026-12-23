package com.ondemandmonitoring.media.messaging;

import com.ondemandmonitoring.media.service.IMediaValidationService;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class S3EventMessageProcessor {

    private final ObjectMapper mapper;
    private final IMediaValidationService validation;

    /** True only if every record can be acknowledged together. */
    public boolean process(String body) throws Exception {
        JsonNode root = mapper.readTree(body);

        if (root.has("Message")) {
            root = mapper.readTree(root.path("Message").asText());
        }

        if ("s3:TestEvent".equals(root.path("Event").asText())) {
            return true;
        }

        JsonNode records = root.path("Records");

        if (!records.isArray()) {
            throw new IllegalArgumentException("Expected S3 Records array");
        }

        boolean acknowledge = true;
        for (JsonNode record : records) {
            String name = record.path("eventName").asText();

            if (!name.startsWith("ObjectCreated:")) {
                continue;
            }

            String bucket = record
                    .path("s3")
                    .path("bucket")
                    .path("name")
                    .asText();

            String encodedKey = record
                    .path("s3")
                    .path("object")
                    .path("key")
                    .asText();

            String key = URLDecoder.decode(encodedKey, StandardCharsets.UTF_8);

            String sequencer = record
                    .path("s3")
                    .path("object")
                    .path("sequencer")
                    .asText();

            if (bucket.isBlank() || key.isBlank() || sequencer.isBlank()) {
                throw new IllegalArgumentException(
                        "Incomplete S3 ObjectCreated record");
            }

            // Process the other records even if one upload is not visible locally.
            if (validation.processObjectCreated(bucket, key, sequencer)
                    == IMediaValidationService.Outcome.UNMATCHED_UPLOAD) {
                acknowledge = false;
            }
        }
        return acknowledge;
    }
}
