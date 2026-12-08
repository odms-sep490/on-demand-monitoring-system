package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.imagequality.DeliveryImageQualityReader;
import com.ondemandmonitoring.imagequality.ImageQualityService;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.mission.dto.response.ChecklistDeliverySuggestionResponse;
import com.ondemandmonitoring.mission.service.IChecklistEvidenceService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Only enqueue this execution's eligible images, outside the checklist read transaction. */
@Service
@RequiredArgsConstructor
public class ChecklistDeliverySuggestionService {
    private final IChecklistEvidenceService evidence;
    private final DeliveryImageQualityReader signals;
    private final ImageQualityService quality;

    public ChecklistDeliverySuggestionResponse suggest(String missionId, String executionId, boolean startChecks) {
        // Authorizes the inspector, stage and checklist before touching quality jobs or storage.
        var suggestion = evidence.getDeliverySuggestion(missionId, executionId);
        Set<String> candidateIds = suggestion.candidates().stream()
                .map(ChecklistDeliverySuggestionResponse.Candidate::evidenceId).collect(Collectors.toSet());
        var assets = new LinkedHashMap<String, MediaAsset>();
        evidence.active(missionId).stream()
                .filter(link -> candidateIds.contains(link.getId())
                        && executionId.equals(link.getMissionChecklistExecution().getId()))
                .map(link -> link.getMediaAsset())
                .filter(asset -> "IMAGE".equals(asset.getType()) && missionId.equals(asset.getMissionId()))
                .forEach(asset -> assets.putIfAbsent(asset.getId(), asset));
        var current = signals.read(missionId, List.copyOf(assets.values()));
        var warnings = new ArrayList<String>();
        for (var asset : assets.values()) {
            var signal = current.get(asset.getId());
            // Human vetoes and current technical failures are results too: never erase or auto-pass them.
            if (signal != null && (signal.humanDecision() != null || signal.technicalDecision() != null)) continue;
            try {
                String status = startChecks
                        ? (String) quality.ensureSuggestionCheck(missionId, asset.getId()).get("status")
                        : quality.suggestionStatus(missionId, asset);
                if ("PENDING".equals(status) || "PROCESSING".equals(status)) add(warnings, "QUALITY_CHECKS_PENDING");
                if ("FAILED".equals(status) || "CANCELLED".equals(status)) add(warnings, "QUALITY_CHECK_FAILED");
                if ("UNAVAILABLE".equals(status)) add(warnings, "QUALITY_CHECK_UNAVAILABLE");
            } catch (ResponseStatusException failure) {
                if (failure.getStatusCode().value() == 401 || failure.getStatusCode().value() == 403
                        || failure.getStatusCode().value() == 404) throw failure;
                add(warnings, failure.getStatusCode().value() == 429 ? "QUALITY_CHECK_RATE_LIMIT"
                        : failure.getStatusCode().value() == 413 ? "QUALITY_CHECK_IMAGE_TOO_LARGE" : "QUALITY_CHECK_UNAVAILABLE");
            }
        }
        var latest = startChecks ? evidence.getDeliverySuggestion(missionId, executionId) : suggestion;
        var combined = new ArrayList<>(latest.warnings());
        if (warnings.contains("QUALITY_CHECKS_PENDING")) combined.remove("INSUFFICIENT_RECOMMENDABLE_IMAGES");
        warnings.forEach(code -> add(combined, code));
        return latest.withWarnings(combined);
    }

    private static void add(List<String> warnings, String code) {
        if (!warnings.contains(code)) warnings.add(code);
    }
}
