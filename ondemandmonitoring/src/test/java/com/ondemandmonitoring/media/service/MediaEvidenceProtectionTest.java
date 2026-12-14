package com.ondemandmonitoring.media.service;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.media.repository.*;
import com.ondemandmonitoring.media.service.impl.*;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.mission.domain.MissionResult;
import com.ondemandmonitoring.mission.enums.MissionResultApprovalStatus;
import com.ondemandmonitoring.device.service.IDeviceService;
import org.springframework.core.env.Environment;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class MediaEvidenceProtectionTest {
    @Test void evidenceHistoryDeniesDeleteBeforeAnyStorageMutation() {
        var media=mock(MediaAssetRepository.class); var evidence=mock(MissionChecklistEvidenceRepository.class);
        var lock=new com.ondemandmonitoring.mission.service.impl.MissionMediaEvidenceGuardImpl(media,mock(MissionRepository.class),mock(MissionResultRepository.class),evidence,mock(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class));
        var storage=mock(IMediaObjectStorage.class); var asset=new MediaAsset(); asset.setId("a"); asset.setDeviceId("d");
        when(media.findById("a")).thenReturn(Optional.of(asset)); when(evidence.existsByMediaAsset_Id("a")).thenReturn(true);
        var service=new MediaAssetServiceImpl(storage,mock(IResultRetentionAccessService.class),mock(Environment.class),mock(IDeviceService.class),media,mock(com.ondemandmonitoring.mission.service.IMissionMediaAccessService.class),mock(com.ondemandmonitoring.mission.service.IMissionMediaEvidenceGuard.class), org.mockito.Mockito.mock(com.ondemandmonitoring.media.service.impl.MediaObjectCleanupImpl.class));
        var commandLock=mock(com.ondemandmonitoring.mission.service.IMissionMediaEvidenceGuard.class); org.springframework.test.util.ReflectionTestUtils.setField(service,"missionLock",commandLock);
        doAnswer(call->{lock.requireDeletable("a");return null;}).when(commandLock).requireDeletable("a");
        assertEquals(ErrorCode.MEDIA_EVIDENCE_PROTECTED,assertThrows(ApiException.class,()->service.deleteByDeviceAndId("d","a")).getErrorCode());
        verifyNoInteractions(storage); verify(media,never()).delete(any());
    }
    @Test void approvedActiveEvidenceCannotBeRejected() {
        var evidence=mock(MissionChecklistEvidenceRepository.class); var results=mock(MissionResultRepository.class);
        when(evidence.existsByMediaAsset_IdAndDetachedAtIsNull("a")).thenReturn(true);
        var result=new MissionResult(); result.setApprovalStatus(MissionResultApprovalStatus.APPROVED); when(results.findByMissionId("m")).thenReturn(Optional.of(result));
        var lock=new com.ondemandmonitoring.mission.service.impl.MissionMediaEvidenceGuardImpl(mock(MediaAssetRepository.class),mock(MissionRepository.class),results,evidence,mock(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class));
        assertThrows(ApiException.class,()->lock.requireMutable("m","a")); result.setApprovalStatus(MissionResultApprovalStatus.REJECTED); assertDoesNotThrow(()->lock.requireMutable("m","a"));
    }
    @Test void cleanupProtectsActiveLinksResultsPublishedRoundsAndReportSources() {
        var evidence=mock(MissionChecklistEvidenceRepository.class);
        var results=mock(MissionResultRepository.class);
        var published=mock(com.ondemandmonitoring.delivery.repository.ResultReviewRoundEvidenceRepository.class);
        var reports=mock(com.ondemandmonitoring.inspectionreport.ReportSourceGuard.class);
        var guard=new com.ondemandmonitoring.mission.service.impl.MissionMediaEvidenceGuardImpl(mock(MediaAssetRepository.class),mock(MissionRepository.class),results,evidence,published);
        org.springframework.test.util.ReflectionTestUtils.setField(guard,"reports",reports);
        assertFalse(guard.hasEvidenceOrResultReferences("unused"));
        when(evidence.existsByMediaAsset_IdAndDetachedAtIsNull("shared")).thenReturn(true);
        when(results.existsByMediaFiles_Id("result")).thenReturn(true);
        when(published.existsByMediaAsset_Id("delivered")).thenReturn(true);
        when(reports.referenced("report",false)).thenReturn(true);
        for (var id:java.util.List.of("shared","result","delivered","report"))
            assertTrue(guard.hasEvidenceOrResultReferences(id),id);
        // Detached link history is retained for audit but does not prevent delayed cleanup.
        when(evidence.existsByMediaAsset_Id("detached")).thenReturn(true);
        assertFalse(guard.hasEvidenceOrResultReferences("detached"));
    }
}
