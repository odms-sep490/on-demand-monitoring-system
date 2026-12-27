package com.ondemandmonitoring.delivery.dto.response;

import java.time.Instant;
import java.util.List;

public record ResultRevisionTicketReviewResponse(String ticketId, String ticketCode, String orderId,
        String reviewRoundId, int roundNumber, Long roundVersion, Instant publishedAt, String generalNote,
        Instant submittedAt, List<Item> items, List<OutOfScopeItem> outOfScopeItems) {
    public record OutOfScopeItem(String caseItemId, String orderChecklistItemId, String title,
            String explanation, String status, boolean canAcknowledge,
            String objectId, String objectName) {
        public OutOfScopeItem(String caseItemId, String orderChecklistItemId, String title,
                String explanation, String status, boolean canAcknowledge) {
            this(caseItemId, orderChecklistItemId, title, explanation, status, canAcknowledge, null, null);
        }
    }
    public record Item(String roundItemId, String orderChecklistItemId, String title, String description,
            List<String> executionSteps, List<String> inputRequirements, List<String> expectedOutputs,
            String missionId, String missionCode, String reasonCode, String note, List<String> roundEvidenceIds,
            List<ResultReviewResponse.Evidence> evidence, int roundNumber,
            String objectId, String objectName) {
        public Item(String roundItemId, String orderChecklistItemId, String title, String description,
                List<String> executionSteps, List<String> inputRequirements, List<String> expectedOutputs,
                String missionId, String missionCode, String reasonCode, String note, List<String> roundEvidenceIds,
                List<ResultReviewResponse.Evidence> evidence, int roundNumber) {
            this(roundItemId, orderChecklistItemId, title, description, executionSteps, inputRequirements,
                    expectedOutputs, missionId, missionCode, reasonCode, note, roundEvidenceIds, evidence,
                    roundNumber, null, null);
        }
    }
}
