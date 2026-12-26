package com.ondemandmonitoring.media.policy;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection;
import com.ondemandmonitoring.mission.inspection.enums.*;
import com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MediaDossierUploadPolicyTest {
    final InspectionCorrectionRepository corrections = mock(InspectionCorrectionRepository.class);
    final IMissionAuthorizationService authorization = mock(IMissionAuthorizationService.class);
    final MediaDossierUploadPolicy policy = new MediaDossierUploadPolicy(corrections, authorization);

    InspectionCorrection open() {
        var mission = new Mission(); mission.setId("mission");
        var correction = new InspectionCorrection(); correction.setMission(mission);
        correction.setMode(InspectionCorrectionMode.DOSSIER_ADJUSTMENT);
        correction.setStatus(InspectionCorrectionStatus.OPEN);
        when(corrections.findById("correction")).thenReturn(Optional.of(correction));
        when(authorization.canAttachChecklistEvidence("mission")).thenReturn(true);
        return correction;
    }
    @Test void requiresCorrectionIdWhenDossierReopens() {
        policy.requireOpen("mission", null);
        when(corrections.existsByMission_IdAndStatus("mission", InspectionCorrectionStatus.OPEN)).thenReturn(true);
        assertThatThrownBy(() -> policy.requireOpen("mission", null)).isInstanceOf(ApiException.class);
        open();
        policy.requireOpen("mission", "correction");
    }

    @Test void acceptsOnlyAnAuthorizedOpenDossierRequest() {
        open(); assertThatCode(() -> policy.requireOpen("mission", "correction")).doesNotThrowAnyException();
    }
    @Test void doesNotGrantPermissionToAnUnassignedUser() {
        open(); when(authorization.canAttachChecklistEvidence("mission")).thenReturn(false);
        assertThatThrownBy(() -> policy.requireOpen("mission", "correction")).isInstanceOf(ApiException.class);
        verifyNoInteractions(corrections);
    }
    @Test void rejectsUnknownRequest() {
        open(); assertThatThrownBy(() -> policy.requireOpen("mission", "unknown")).isInstanceOf(ApiException.class);
    }
    @Test void rejectsAnotherMission() {
        var c = open(); c.getMission().setId("other");
        assertThatThrownBy(() -> policy.requireOpen("mission", "correction")).isInstanceOf(ApiException.class);
    }
    @Test void rejectsSubmittedAndResolvedRequests() {
        var c = open();
        for (var status : new InspectionCorrectionStatus[]{InspectionCorrectionStatus.SUBMITTED, InspectionCorrectionStatus.RESOLVED}) {
            c.setStatus(status);
            assertThatThrownBy(() -> policy.requireOpen("mission", "correction")).isInstanceOf(ApiException.class);
        }
    }
    @Test void doesNotRelaxSupplementalFlightUploads() {
        open().setMode(InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT);
        assertThatThrownBy(() -> policy.requireOpen("mission", "correction")).isInstanceOf(ApiException.class);
    }
    @Test void leavesFlightPolicyUntouchedWhenNoContextIsProvided() {
        policy.requireOpen("mission", null); verifyNoInteractions(authorization);
        verify(corrections).existsByMission_IdAndStatus("mission", InspectionCorrectionStatus.OPEN);
    }
}
