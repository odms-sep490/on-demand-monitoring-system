package com.ondemandmonitoring.imagequality;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.media.enums.*;
import com.ondemandmonitoring.media.repository.MediaAssetRepository;
import com.ondemandmonitoring.media.service.*;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

class ImageQualityServiceTest {
    final JdbcTemplate db=mock(JdbcTemplate.class);
    final MediaAssetRepository media=mock(MediaAssetRepository.class);
    final ICustomerMediaService customer=mock(ICustomerMediaService.class);
    final IMissionAuthorizationService authorization=mock(IMissionAuthorizationService.class);
    final IResultRetentionAccessService retention=mock(IResultRetentionAccessService.class);
    final AuthenticatedUserResolver user=mock(AuthenticatedUserResolver.class,RETURNS_DEEP_STUBS);
    final TransactionTemplate tx=mock(TransactionTemplate.class);
    final ImageQualityService service=new ImageQualityService(db,tx,media,customer,
            mock(IMediaObjectStorage.class),retention,authorization,user,new ObjectMapper());
    MediaAsset asset() {
        MediaAsset asset=mock(MediaAsset.class);
        when(asset.getId()).thenReturn("media"); when(asset.getMissionId()).thenReturn("mission"); when(asset.getType()).thenReturn("IMAGE");
        when(asset.getStorageStatus()).thenReturn(MediaStorageStatus.AVAILABLE);
        when(asset.getMediaStatus()).thenReturn(MediaStatus.AVAILABLE);
        when(asset.getValidatedAt()).thenReturn(Instant.now()); when(asset.getFileSize()).thenReturn(1024L);
        when(media.findById("media")).thenReturn(Optional.of(asset)); service.maxBytes=8388608;
        return asset;
    }
    @Test void customerRequiresExistingOriginalEntitlement() {
        asset(); service.authorize("media",true);
        verify(customer).getAvailable("media"); verify(customer).createOriginalDownload("media"); verify(retention).requireAccessible(any());
    }
    @Test void deniedCustomerCannotReadStoredObject() {
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN)).when(customer).createOriginalDownload("media");
        assertThrows(ResponseStatusException.class,()->service.authorize("media",true)); verifyNoInteractions(media);
    }
    @Test void unrelatedStaffDenied() {
        asset(); assertThrows(ResponseStatusException.class,()->service.authorize("media",false));
    }
    @Test void managerUsesExistingAuthorization() {
        asset(); when(authorization.canManageMissions()).thenReturn(true); service.authorize("media",false);
    }
    @Test void removedAndExpiredMediaDenied() {
        var asset=asset(); when(asset.getMediaStatus()).thenReturn(MediaStatus.REMOVED);
        assertThrows(ResponseStatusException.class,()->service.authorize("media",true));
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.GONE)).when(retention).requireAccessible(asset);
        assertThrows(ResponseStatusException.class,()->service.authorize("media",true));
    }
    @Test void tooLargeImageDenied() {
        var asset=asset(); when(asset.getFileSize()).thenReturn(99999999L);
        assertThrows(ResponseStatusException.class,()->service.authorize("media",true));
    }
    @Test void disabledFeatureFailsClosed() {
        assertThrows(ResponseStatusException.class,()->service.request("media",UUID.randomUUID(),"PANORAMA",true)); verifyNoInteractions(media,customer);
    }
    @Test void customerCannotReadOtherRequestersCheck() {
        service.enabled=true;service.token="test";
        when(db.queryForObject(anyString(),eq(Boolean.class))).thenReturn(true);
        when(user.getCurrentUser().getId()).thenReturn("customer-a");
        when(user.getCurrentUser().getRole().getCode()).thenReturn(com.ondemandmonitoring.role.enumeration.RoleCode.CUSTOMER);
        UUID id=UUID.randomUUID();
        when(db.queryForList(contains("requested_by from"),eq(id))).thenReturn(List.of(new HashMap<>(Map.of("requested_by","customer-b","media_id","media"))));
        assertThrows(ResponseStatusException.class,()->service.read(id)); verifyNoInteractions(customer,media);
    }

    void configured() {
        service.enabled=true; service.token="test";
        when(db.queryForObject(anyString(),eq(Boolean.class))).thenReturn(true);
        when(user.getCurrentUser().getRole().getCode()).thenReturn(com.ondemandmonitoring.role.enumeration.RoleCode.STAFF);
    }
    @Test void readOnlyCrewCanListHistoryAndReadAnExistingQualityResult() {
        configured(); asset(); when(authorization.canViewMissionMedia("mission")).thenReturn(true);
        UUID id=UUID.randomUUID();
        when(db.queryForList(contains("requested_by from"),eq(id))).thenAnswer(call ->
            List.of(new HashMap<>(Map.of("media_id","media","mission_id","mission","requested_by","another-reviewer"))));
        service.mission("mission"); service.history("media",false);
        assertEquals("media",service.read(id).get("media_id"));
        verify(retention,atLeastOnce()).requireAccessible(any());
        verify(db,never()).update(anyString(),any(Object[].class));
    }
    @Test void readOnlyCrewCannotRequestBatchReviewOrCancelStoredChecks() {
        configured(); asset(); when(authorization.canViewMissionMedia("mission")).thenReturn(true);
        UUID id=UUID.randomUUID();
        when(db.queryForList(contains("requested_by from"),eq(id))).thenAnswer(call ->
            List.of(new HashMap<>(Map.of("media_id","media","mission_id","mission","status","COMPLETED"))));
        for (Runnable action : List.<Runnable>of(
                () -> service.request("media",UUID.randomUUID(),"PANORAMA",false),
                () -> service.batch("mission",UUID.randomUUID(),"PANORAMA"),
                () -> service.review(id,"PASS","Saved decision"),
                () -> service.cancel(id))) {
            assertEquals("QUALITY_REVIEW_FORBIDDEN",assertThrows(ResponseStatusException.class, action::run).getReason());
        }
        verify(db,never()).update(anyString(),any(Object[].class));
    }
    @Test void unrelatedStaffCannotListOrReadExistingResults() {
        configured(); asset();
        assertEquals("QUALITY_VIEW_FORBIDDEN",assertThrows(ResponseStatusException.class,()->service.mission("mission")).getReason());
        assertEquals("QUALITY_VIEW_FORBIDDEN",assertThrows(ResponseStatusException.class,()->service.history("media",false)).getReason());
    }
    @Test void reviewerPermissionAloneDoesNotGrantUnrelatedMediaReadAccess() {
        configured(); asset(); when(authorization.canReviewImageQuality("mission")).thenReturn(true);
        assertThrows(ResponseStatusException.class,()->service.request("media",UUID.randomUUID(),"PANORAMA",false));
        verify(db,never()).update(anyString(),any(Object[].class));
    }
    @Test void suggestionReusesProcessingJobWithSelectionPermissionAndDoesNotRequireLegacyReviewStage() {
        configured(); asset();
        when(authorization.canViewMissionMedia("mission")).thenReturn(true);
        when(authorization.canSelectCustomerEvidence("mission")).thenReturn(true);
        when(tx.execute(any())).thenAnswer(call -> ((org.springframework.transaction.support.TransactionCallback<?>) call.getArgument(0))
                .doInTransaction(mock(org.springframework.transaction.TransactionStatus.class)));
        when(db.queryForList(contains("select status from image_quality_check"), any(Object[].class)))
                .thenReturn(List.of(Map.of("status", "PROCESSING")));
        assertEquals("PROCESSING", service.ensureSuggestionCheck("mission", "media").get("status"));
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test void suggestionDoesNotQueueAnotherCheckWhenWorkerCompletesBeforeLockAcquisition() {
        configured(); asset();
        when(authorization.canViewMissionMedia("mission")).thenReturn(true);
        when(authorization.canSelectCustomerEvidence("mission")).thenReturn(true);
        when(tx.execute(any())).thenAnswer(call -> ((org.springframework.transaction.support.TransactionCallback<?>) call.getArgument(0))
                .doInTransaction(mock(org.springframework.transaction.TransactionStatus.class)));
        var signals = mock(DeliveryImageQualityReader.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "suggestionSignals", signals);
        when(signals.read(eq("mission"), anyList())).thenReturn(Map.of("media",
                new DeliveryImageQualityReader.Signal("check", null, "PASS", 1L)));
        assertEquals("COMPLETED", service.ensureSuggestionCheck("mission", "media").get("status"));
        verify(db, never()).update(anyString(), any(Object[].class));
    }

}
