package com.ondemandmonitoring.delivery.dto.response;

import com.ondemandmonitoring.delivery.enums.DeliveryEvidenceChangeType;
import com.ondemandmonitoring.delivery.enums.DeliveryStatus;
import com.ondemandmonitoring.order.enums.RequiredEvidenceType;
import com.ondemandmonitoring.media.enums.MediaDerivativeStatus;
import java.time.Instant;
import java.util.List;

public record ManagerDeliveryChecklistsResponse(
        String orderId,
        DeliveryStatus deliveryStatus,
        Long deliveryVersion,
        String currentReviewRoundId,
        Long currentReviewRoundVersion,
        List<Checklist> checklists,
        com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy.Context quantityContext) {

    public record Checklist(
            String orderChecklistItemId,
            String title,
            int minimumImageCount,
            int minimumVideoCount,
            int minimumEvidenceCount,
            RequiredEvidenceType requiredEvidenceType,
            List<Asset> eligibleMedia,
            List<Asset> currentBundle,
            String objectId,
            String objectName) {
        public Checklist(
                String orderChecklistItemId,
                String title,
                int minimumImageCount,
                int minimumVideoCount,
                int minimumEvidenceCount,
                RequiredEvidenceType requiredEvidenceType,
                List<Asset> eligibleMedia,
                List<Asset> currentBundle) {
            this(orderChecklistItemId, title, minimumImageCount, minimumVideoCount, minimumEvidenceCount,
                    requiredEvidenceType, eligibleMedia, currentBundle, null, null);
        }
    }

    public record Asset(
            String roundEvidenceId,
            String mediaAssetId,
            String type,
            String fileName,
            Long size,
            Instant capturedAt,
            String missionId,
            String missionCode,
            String url,
            String thumbnailUrl,
            String previewUrl,
            Instant urlExpiresAt,
            String accessReason,
            DeliveryEvidenceChangeType changeType,
            MediaDerivativeStatus previewStatus, String contentKey) {}
}
