package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy;
import com.ondemandmonitoring.mission.domain.MissionChecklistEvidence;
import com.ondemandmonitoring.mission.domain.MissionChecklistExecution;
import com.ondemandmonitoring.mission.enums.ChecklistExecutionStatus;
import java.util.*;
import java.util.function.Function;

/** The same distinct-file allocation applies to captured evidence and selected customer files. */
public final class MissionEvidenceQuantityPolicy {
    private MissionEvidenceQuantityPolicy() {}

    public static boolean customerSelectionConflict(List<MissionChecklistExecution> actual, List<MissionChecklistEvidence> links,
            Map<String,MissionChecklistExecution> delegated, Function<String,List<MissionChecklistEvidence>> loadActive) {
        Set<String> selected=new HashSet<>();
        Map<String,List<MissionChecklistEvidence>> cache=new HashMap<>();
        for (var original:actual) {
            var execution=delegated.getOrDefault(original.getId(),original);
            var source=execution==original?links:cache.computeIfAbsent(execution.getMissionId(),loadActive);
            for (var link:source) if (link.getDetachedAt()==null && link.getMediaAsset()!=null && link.isSelectedForCustomer()
                    && execution.getId().equals(link.getMissionChecklistExecution().getId())
                    && !selected.add(DeliveryMediaQuantityPolicy.contentKey(link.getMediaAsset()))) return true;
        }
        return false;
    }
    public static DeliveryMediaQuantityPolicy.Summary evaluate(
            List<MissionChecklistExecution> actual, List<MissionChecklistEvidence> links,
            Map<String, MissionChecklistExecution> delegated,
            Function<String, List<MissionChecklistEvidence>> loadActive, boolean customerSelection) {
        // An explicitly reported inability retains its existing exception/reporting workflow.
        var applicable = actual.stream().filter(e -> customerSelection ||
                e.getExecutionStatus() != ChecklistExecutionStatus.UNABLE_TO_VERIFY).toList();
        var requirements = applicable.stream().map(e -> DeliveryMediaQuantityPolicy.requirement(e.getOrderChecklistItem())).toList();
        Map<String, List<DeliveryMediaQuantityPolicy.File>> bundles = new LinkedHashMap<>();
        Map<String, List<MissionChecklistEvidence>> supplemental = new HashMap<>();
        var eligibility = new ChecklistEvidencePolicy();
        for (var original : applicable) {
            var execution = delegated.getOrDefault(original.getId(), original);
            var source = execution == original ? links : supplemental.computeIfAbsent(execution.getMissionId(), loadActive);
            bundles.put(original.getOrderChecklistItem().getId(), source.stream()
                    .filter(link -> link.getDetachedAt() == null && (!customerSelection || link.isSelectedForCustomer())
                            && execution.getId().equals(link.getMissionChecklistExecution().getId())
                            && link.getMediaAsset() != null
                            && eligibility.ineligibilityReason(link.getMediaAsset(), customerSelection) == null)
                    .map(link -> DeliveryMediaQuantityPolicy.file(link.getMediaAsset())).toList());
        }
        return DeliveryMediaQuantityPolicy.evaluate(new DeliveryMediaQuantityPolicy.Context(requirements, Map.of(), 0, 0), bundles);
    }
}
