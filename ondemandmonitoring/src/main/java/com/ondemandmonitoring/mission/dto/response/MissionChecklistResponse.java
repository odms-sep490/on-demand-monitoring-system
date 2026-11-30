package com.ondemandmonitoring.mission.dto.response;

import java.util.List;

public record MissionChecklistResponse(String missionId, boolean legacySnapshot,
        boolean readyForSubmission, List<ChecklistExecutionResponse> executions,
        boolean checklistEvidenceReady, boolean readyForMissionCompletion, boolean readyForFinalApproval,
        List<String> blockingReasons,
        com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy.Summary deliveryQuantity,
        com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy.Summary evidenceQuantity) {
    public MissionChecklistResponse(String missionId, boolean legacySnapshot, boolean readyForSubmission,
            List<ChecklistExecutionResponse> executions, boolean checklistEvidenceReady,
            boolean readyForMissionCompletion, boolean readyForFinalApproval, List<String> blockingReasons,
            com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy.Summary deliveryQuantity) {
        this(missionId, legacySnapshot, readyForSubmission, executions, checklistEvidenceReady,
                readyForMissionCompletion, readyForFinalApproval, blockingReasons, deliveryQuantity, null);
    }
    public MissionChecklistResponse(String missionId, boolean legacySnapshot, boolean readyForSubmission,
            List<ChecklistExecutionResponse> executions, boolean checklistEvidenceReady,
            boolean readyForMissionCompletion, boolean readyForFinalApproval, List<String> blockingReasons) {
        this(missionId, legacySnapshot, readyForSubmission, executions, checklistEvidenceReady,
                readyForMissionCompletion, readyForFinalApproval, blockingReasons, null);
    }
}
