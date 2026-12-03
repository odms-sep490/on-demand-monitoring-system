package com.ondemandmonitoring.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.ai.client.OpenRouterChatClient;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MimiLlmRouterServiceTest {

    @Test
    void sanitizesValidAndInvalidFieldsFromLlmResponse() {
        OpenRouterChatClient client = mock(OpenRouterChatClient.class);
        when(client.complete(anyString(), anyString())).thenReturn(new OpenRouterChatClient.Completion(
                "openrouter/test-model",
                """
                {
                  "intent": "FILL_FIELDS",
                  "reply": "Dạ, MiMi đã chọn mục đích Đo đạc, khảo sát, giám sát từ trên cao rồi nha!",
                  "draftPatch": {
                    "serviceId": "svc-build",
                    "flightPurpose": "SURVEY_MONITORING",
                    "monitoringRelationship": "INVALID_ENUM",
                    "siteContactPhone": "0903 111 222",
                    "preferredTimeId": "hallucinated-time"
                  },
                  "navigation": "NEXT_STEP",
                  "targetStep": null,
                  "mapAction": { "type": "NONE" },
                  "checklistAction": { "type": "NONE" },
                  "openSubmitConfirm": false
                }
                """,
                "stop",
                120,
                0));

        MimiLlmRouterService svc = new MimiLlmRouterService(client, new ObjectMapper());
        var req = new MimiLlmRouterService.RouteRequest(
                "Tôi muốn giám sát ở trên cao",
                1,
                Map.of("serviceId", "svc-build"),
                List.of(new MimiLlmRouterService.ServiceOption("svc-build", "Giám sát công trình", "", 3500000L)),
                List.of(new MimiLlmRouterService.TimeOption("slot-morning", "Buổi sáng")),
                List.of(),
                List.of());

        var res = svc.route(req);
        assertThat(res.handled()).isTrue();
        assertThat(res.intent()).isEqualTo("FILL_FIELDS");
        assertThat(res.draftPatch()).containsEntry("serviceId", "svc-build");
        assertThat(res.draftPatch()).containsEntry("flightPurpose", "SURVEY_MONITORING");
        assertThat(res.draftPatch()).containsEntry("siteContactPhone", "0903111222");
        assertThat(res.draftPatch()).doesNotContainKey("monitoringRelationship");
        assertThat(res.draftPatch()).doesNotContainKey("preferredTimeId");
        assertThat(res.navigation()).isEqualTo("NEXT_STEP");
    }
}
