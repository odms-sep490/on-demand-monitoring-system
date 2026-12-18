package com.ondemandmonitoring.ai.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.ai.config.ChecklistVisionProperties;
import com.ondemandmonitoring.ai.config.OpenRouterProperties;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercise production request serialization and response parsing without any network access. */
public final class OpenRouterFixture implements AutoCloseable {
    private final ObjectMapper mapper = new ObjectMapper();
    private final CloseableHttpClient http = mock(CloseableHttpClient.class);
    public final ChecklistImageVisionClient client;

    public OpenRouterFixture() {
        var config = new ChecklistVisionProperties();
        config.setEnabled(true);
        config.setProvider(ChecklistVisionProperties.Provider.OPENROUTER);
        config.setModel("qwen/qwen4-35b-a3b");
        config.setApiKey("test-only");
        client = new ChecklistImageVisionClient(config, new OpenRouterProperties(), mapper, http);
    }

    public void respond(String expectedCriterion, String code, String label, String verdict, String observation)
            throws IOException {
        doAnswer(call -> {
            HttpPost post = call.getArgument(1);
            assertEquals("https://openrouter.ai/api/v1/chat/completions", post.getUri().toString());
            var request = mapper.readTree(post.getEntity().getContent());
            assertEquals("qwen/qwen4-35b-a3b", request.path("model").asText());
            var messages = request.path("messages").toString();
            assertTrue(messages.contains(expectedCriterion), "Expected the saved criterion in the request");
            assertTrue(messages.contains("data:image/jpeg;base64,"));
            String content = mapper.writeValueAsString(Map.of("findings", Map.of(code,
                    Map.of("localizedLabel", label, "verdict", verdict, "observation", observation))));
            String body = mapper.writeValueAsString(Map.of("choices", List.of(
                    Map.of("finish_reason", "stop", "message", Map.of("content", content)))));
            var response = new BasicClassicHttpResponse(200);
            response.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
            return response;
        }).when(http).executeOpen(isNull(), any(HttpPost.class), isNull());
    }

    @Override public void close() throws IOException {
        client.close();
    }
}
