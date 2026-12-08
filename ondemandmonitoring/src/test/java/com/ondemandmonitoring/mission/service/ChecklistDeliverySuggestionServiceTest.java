package com.ondemandmonitoring.mission.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ondemandmonitoring.imagequality.DeliveryImageQualityReader;
import com.ondemandmonitoring.imagequality.ImageQualityService;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.mission.domain.MissionChecklistEvidence;
import com.ondemandmonitoring.mission.domain.MissionChecklistExecution;
import com.ondemandmonitoring.mission.dto.response.ChecklistDeliverySuggestionResponse;
import com.ondemandmonitoring.mission.dto.response.ChecklistDeliverySuggestionResponse.Candidate;
import com.ondemandmonitoring.mission.dto.response.ChecklistDeliverySuggestionResponse.Recommendation;
import com.ondemandmonitoring.mission.service.impl.ChecklistDeliverySuggestionService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ChecklistDeliverySuggestionServiceTest {
    final IChecklistEvidenceService evidence = mock(IChecklistEvidenceService.class);
    final DeliveryImageQualityReader signals = mock(DeliveryImageQualityReader.class);
    final ImageQualityService quality = mock(ImageQualityService.class);
    final ChecklistDeliverySuggestionService service = new ChecklistDeliverySuggestionService(evidence, signals, quality);
    final MissionChecklistEvidence image = link("one", "execution", "IMAGE");

    @BeforeEach void setup() {
        when(evidence.getDeliverySuggestion("mission", "execution")).thenReturn(new ChecklistDeliverySuggestionResponse(
                7, "policy", 1, 0, List.of(), List.of("INSUFFICIENT_RECOMMENDABLE_IMAGES"),
                List.of(new Candidate("one", Recommendation.REVIEW, List.of("QUALITY_NOT_CHECKED"), null)), false));
        when(evidence.active("mission")).thenReturn(List.of(image));
        when(signals.read(anyString(), anyList())).thenReturn(Map.of());
    }

    @Test void queuesOnlyEligibleImagesOfThisChecklistAndDoesNotSelectOrApproveAnything() {
        when(evidence.active("mission")).thenReturn(List.of(image, link("other", "other", "IMAGE"), link("clip", "execution", "VIDEO")));
        when(quality.ensureSuggestionCheck("mission", "media-one")).thenReturn(Map.of("status", "PENDING"));
        var result = service.suggest("mission", "execution", true);
        assertTrue(result.warnings().contains("QUALITY_CHECKS_PENDING"));
        assertTrue(result.suggestedImageEvidenceIds().isEmpty());
        verify(quality).ensureSuggestionCheck("mission", "media-one");
        verifyNoMoreInteractions(quality);
        verify(evidence, never()).selectForCustomer(any(), any(), any());
    }

    @Test void reusesCurrentTechnicalAndHumanDecisionsIncludingVetoes() {
        for (var signal : List.of(new DeliveryImageQualityReader.Signal("check", null, "PASS", 1L),
                new DeliveryImageQualityReader.Signal("review", "FAIL", null, 1L))) {
            when(signals.read(anyString(), anyList())).thenReturn(Map.of("media-one", signal));
            service.suggest("mission", "execution", true);
        }
        verifyNoInteractions(quality);
    }

    @Test void realtimeReadsNeverEnqueueOrRetryFailedJobs() {
        when(quality.suggestionStatus("mission", image.getMediaAsset())).thenReturn("FAILED");
        var result = service.suggest("mission", "execution", false);
        assertTrue(result.warnings().contains("QUALITY_CHECK_FAILED"));
        verify(quality, never()).ensureSuggestionCheck(any(), any());
    }

    @Test void unauthorizedChecklistNeverTouchesQualityOrReadsOtherEvidence() {
        when(evidence.getDeliverySuggestion("mission", "execution"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class, () -> service.suggest("mission", "execution", true));
        verify(evidence, never()).active(any());
        verifyNoInteractions(signals, quality);
    }

    @Test void unavailableWorkerDoesNotInventPassingResults() {
        when(quality.ensureSuggestionCheck(any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "QUALITY_NOT_CONFIGURED"));
        var result = service.suggest("mission", "execution", true);
        assertTrue(result.warnings().contains("QUALITY_CHECK_UNAVAILABLE"));
        assertEquals(0, result.suggestedImageCount());
    }

    @Test void revokedMediaPermissionIsNeverSwallowed() {
        when(quality.ensureSuggestionCheck(any(), any())).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(ResponseStatusException.class, () -> service.suggest("mission", "execution", true));
    }

    private static MissionChecklistEvidence link(String id, String executionId, String type) {
        var execution = new MissionChecklistExecution(); execution.setId(executionId);
        var media = new MediaAsset(); media.setId("media-" + id); media.setMissionId("mission"); media.setType(type);
        var link = new MissionChecklistEvidence(); link.setId(id); link.setMissionId("mission");
        link.setMediaAsset(media); link.setMissionChecklistExecution(execution);
        return link;
    }
}
