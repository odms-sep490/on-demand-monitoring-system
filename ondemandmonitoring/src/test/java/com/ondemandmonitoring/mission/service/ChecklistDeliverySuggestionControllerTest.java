package com.ondemandmonitoring.mission.service;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.ondemandmonitoring.mission.controller.ChecklistEvidenceController;
import com.ondemandmonitoring.mission.dto.response.ChecklistDeliverySuggestionResponse;
import com.ondemandmonitoring.mission.service.impl.ChecklistDeliverySuggestionService;
import com.ondemandmonitoring.mission.service.impl.ChecklistImageContentAssessmentService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ChecklistDeliverySuggestionControllerTest {
    @Test void onlyPostStartsQualityChecksWhileGetReadsProgress() throws Exception {
        var suggestions = mock(ChecklistDeliverySuggestionService.class);
        var response = new ChecklistDeliverySuggestionResponse(7, "policy", 4, 0, List.of(),
                List.of("QUALITY_CHECKS_PENDING"), List.of(), false);
        when(suggestions.suggest("m", "e", true)).thenReturn(response);
        when(suggestions.suggest("m", "e", false)).thenReturn(response);
        var mvc = MockMvcBuilders.standaloneSetup(new ChecklistEvidenceController(
                mock(IChecklistEvidenceService.class), mock(ChecklistImageContentAssessmentService.class), suggestions)).build();
        String url = "/api/missions/m/checklist-executions/e/delivery-suggestion";
        mvc.perform(post(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warnings[0]").value("QUALITY_CHECKS_PENDING"));
        mvc.perform(get(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.executionVersion").value(7));
        verify(suggestions).suggest("m", "e", true);
        verify(suggestions).suggest("m", "e", false);
    }
}
