package com.ondemandmonitoring.media.policy;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode;
import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus;
import com.ondemandmonitoring.mission.inspection.service.InspectionCorrectionLookup;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Call under the Mission lock; a client-supplied context never grants upload permission. */
@Component
@RequiredArgsConstructor
public class MediaDossierUploadPolicy {
    private final InspectionCorrectionLookup corrections;
    private final IMissionAuthorizationService authorization;

    public void requireOpen(String missionId, String correctionId) {
        if (correctionId == null) {
            if (corrections.existsByMission_IdAndStatus(missionId, InspectionCorrectionStatus.OPEN))
                throw new ApiException(ErrorCode.MEDIA_UPLOAD_NOT_ALLOWED,
                        "A correction upload must identify its open dossier adjustment");
            return;
        }
        if (!authorization.canAttachChecklistEvidence(missionId))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        var correction = corrections.findById(correctionId)
                .orElseThrow(() -> new ApiException(ErrorCode.MEDIA_UPLOAD_NOT_ALLOWED,
                        "Inspection correction is unavailable"));
        if (!missionId.equals(correction.getMission().getId())
                || correction.getStatus() != InspectionCorrectionStatus.OPEN
                || correction.getMode() != InspectionCorrectionMode.DOSSIER_ADJUSTMENT)
            throw new ApiException(ErrorCode.MEDIA_UPLOAD_NOT_ALLOWED,
                    "An open dossier adjustment for this Mission is required");
    }
}
