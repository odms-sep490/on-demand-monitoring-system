package com.ondemandmonitoring.mission.service;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.dto.request.*;
import com.ondemandmonitoring.mission.dto.response.*;
import java.util.List;
public interface IChecklistEvidenceService {
    MissionCustomerAllocationResponse getCustomerAllocation(String missionId);
    List<ChecklistEvidenceResponse> applyCustomerAllocation(String missionId, MissionCustomerAllocationRequest request);
    List<ChecklistEvidenceResponse> selectForCustomer(String missionId, String executionId, ChecklistCustomerSelectionRequest request);
    ChecklistDeliverySuggestionResponse getDeliverySuggestion(String missionId, String executionId);
    ChecklistImageAssessmentTarget resolveContentAssessment(
            String missionId, String executionId, String evidenceId, ChecklistImageContentAssessmentRequest request);
    List<ChecklistEvidenceResponse> attach(String missionId, BatchChecklistEvidenceRequest request);
    void transfer(String missionId, TransferChecklistEvidenceRequest request);
    void detach(String missionId, String executionId, String evidenceId, long expectedVersion, String reason);
    List<ChecklistEvidenceCandidate> candidates(String missionId, int page, int size);
    List<MissionChecklistEvidence> active(String missionId);
    ChecklistExecutionResponse enrich(ChecklistExecutionResponse response, MissionChecklistExecution execution, List<MissionChecklistEvidence> evidence);
    boolean readyForInspectorApproval(MissionChecklistExecution execution, List<MissionChecklistEvidence> evidence);
    boolean ready(MissionChecklistExecution execution, List<MissionChecklistEvidence> evidence, boolean finalApproval);
    boolean evidenceRequirementsSatisfied(MissionChecklistExecution execution, List<MissionChecklistEvidence> evidence, boolean finalApproval);
    String readinessFailure(MissionChecklistExecution execution, List<MissionChecklistEvidence> evidence, boolean finalApproval);
}
