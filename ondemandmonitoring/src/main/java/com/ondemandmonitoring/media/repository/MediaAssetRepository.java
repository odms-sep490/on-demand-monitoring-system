package com.ondemandmonitoring.media.repository;

import com.ondemandmonitoring.media.domain.MediaAsset;
import java.util.List;
import java.util.Optional;
import com.ondemandmonitoring.media.enums.MediaStorageStatus;
import com.ondemandmonitoring.media.enums.MediaStatus;
import java.time.Instant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MediaAssetRepository extends JpaRepository<MediaAsset, String> {
        @Query("""
                select m.id from MediaAsset m join m.captureMetadata c
                where m.mission.id = :missionId and c.inspectionCorrectionId = :correctionId
                  and m.createdAt >= :since and m.validatedAt is not null and m.validationError is null
                  and m.storageStatus = com.ondemandmonitoring.media.enums.MediaStorageStatus.AVAILABLE
                  and m.mediaStatus in (com.ondemandmonitoring.media.enums.MediaStatus.AVAILABLE,
                      com.ondemandmonitoring.media.enums.MediaStatus.PENDING_MANAGER_APPROVAL)
                order by m.createdAt, m.id
                """)
        List<String> findValidatedCorrectionUploadIds(String missionId, String correctionId, Instant since);

        @Override
        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        Optional<MediaAsset> findById(String id);

        @Query("""
                select m.id from MediaAsset m left join m.derivative d
                where m.storageProvider = 'S3'
                  and m.storageStatus = com.ondemandmonitoring.media.enums.MediaStorageStatus.AVAILABLE
                  and (m.validatedAt is not null or m.mediaStatus is null)
                  and m.type = :mediaType
                  and (d is null or d.derivativeStatus = com.ondemandmonitoring.media.enums.MediaDerivativeStatus.PENDING
                    or (d.derivativeStatus = com.ondemandmonitoring.media.enums.MediaDerivativeStatus.FAILED
                        and d.derivativeAttemptCount < :maxAttempts
                        and (d.derivativeProcessedAt is null or d.derivativeProcessedAt < :retryBefore))
                    or (d.derivativeStatus = com.ondemandmonitoring.media.enums.MediaDerivativeStatus.PROCESSING
                        and (d.derivativeProcessedAt is null or d.derivativeProcessedAt < :staleBefore)))
                order by m.createdAt, m.id
                """)
        List<String> findDerivativeCandidates(@Param("mediaType") String mediaType,
                                              @Param("staleBefore") Instant staleBefore,
                                              @Param("retryBefore") Instant retryBefore,
                                              @Param("maxAttempts") int maxAttempts,
                                              Pageable pageable);

        @Query("select m.mission.order.id from MediaAsset m where m.id = :mediaId")
        Optional<String> findOrderIdByMediaId(@Param("mediaId") String mediaId);

        @Query("select m.id from MediaAsset m where m.orphanCleanupRequestedAt <= :before and m.storageStatus <> com.ondemandmonitoring.media.enums.MediaStorageStatus.DELETED order by m.orphanCleanupRequestedAt, m.id")
        List<String> findOrphanCleanupCandidates(@Param("before") Instant before, Pageable pageable);
        @Query("""
                select m.id from MediaAsset m
                where m.mission.order.resultExpiresAt is not null
                  and m.mission.order.resultExpiresAt <= :now
                  and m.storageStatus in :statuses
                order by m.mission.order.resultExpiresAt, m.id
                """)
        Page<String> findExpiredStorageCandidateIds(
                        @Param("now") Instant now,
                        @Param("statuses") List<MediaStorageStatus> statuses,
                        Pageable pageable);
        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where m.mission.id = :missionId and (m.mediaStatus is null or m.mediaStatus <> com.ondemandmonitoring.media.enums.MediaStatus.REMOVED) order by m.capturedAt desc, m.id")
        Page<MediaAsset> findMissionCandidates(String missionId, Pageable pageable);
        @Query("select m.mission.id from MediaAsset m where m.id = :id")
        Optional<String> findMissionId(String id);

        @Query("select m.mission.order.resultExpiresAt from MediaAsset m where m.id = :mediaId")
        Optional<Instant> findResultExpiresAtByMediaId(@Param("mediaId") String mediaId);

        @Query("select count(m) from MediaAsset m where m.mission.id = :missionId and m.mediaStatus = :status")
        long countByMissionIdAndMediaStatus(String missionId, MediaStatus status);

        @Query("select count(m) from MediaAsset m where m.mission.id = :missionId and m.mediaStatus in :statuses")
        long countByMissionIdAndMediaStatusIn(String missionId, List<MediaStatus> statuses);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where m.mission.id = :missionId and m.mediaStatus = :status")
        Page<MediaAsset> findByMissionIdAndMediaStatus(
                        String missionId, MediaStatus status, Pageable pageable);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where m.mission.id = :missionId and m.id in :ids and m.mediaStatus = :status")
        Page<MediaAsset> findByMissionIdAndIdInAndMediaStatus(
                        String missionId, java.util.Collection<String> ids, MediaStatus status, Pageable pageable);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select m from MediaAsset m where m.id = :id")
        Optional<MediaAsset> findByIdForUpdate(@Param("id") String id);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("""
                        select m from MediaAsset m
                        where m.mission.id = :missionId
                          and m.deviceAssignment.device.id = :deviceId
                          and m.localMediaId = :localMediaId
                        """)
        Optional<MediaAsset> findByMissionIdAndDeviceIdAndLocalMediaId(
                        String missionId, String deviceId, String localMediaId);

        /** Active content deduplication excludes rejected media and immutable removal tombstones. */
        @Query("""
                        select count(m) > 0 from MediaAsset m
                        where m.mission.id = :missionId
                          and lower(m.checksumSha256) = lower(:checksum)
                          and (m.mediaStatus is null or m.mediaStatus not in (
                              com.ondemandmonitoring.media.enums.MediaStatus.REJECTED,
                              com.ondemandmonitoring.media.enums.MediaStatus.REMOVED))
                        """)
        boolean existsActiveDuplicate(@Param("missionId") String missionId, @Param("checksum") String checksum);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where m.mission.id = :missionId and (m.mediaStatus is null or m.mediaStatus <> com.ondemandmonitoring.media.enums.MediaStatus.REMOVED) order by m.capturedAt desc")
        List<MediaAsset> findByMissionIdOrderByCapturedAtDesc(String missionId);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where m.mission.id in :missionIds and m.mediaStatus = :status order by m.capturedAt desc")
        List<MediaAsset> findByMissionIdInAndMediaStatusOrderByCapturedAtDesc(
                        List<String> missionIds, MediaStatus status);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where m.mission.id = :missionId and (m.mediaStatus is null or m.mediaStatus <> com.ondemandmonitoring.media.enums.MediaStatus.REMOVED) and m.type = :type order by m.capturedAt desc")
        List<MediaAsset> findByMissionIdAndTypeOrderByCapturedAtDesc(String missionId, String type);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where (m.mediaStatus is null or m.mediaStatus <> com.ondemandmonitoring.media.enums.MediaStatus.REMOVED) and m.deviceAssignment.device.id = :deviceId order by m.capturedAt desc")
        List<MediaAsset> findByDeviceIdOrderByCapturedAtDesc(String deviceId);

        @EntityGraph(attributePaths = {"captureMetadata", "derivative", "deviceAssignment"})
        @Query("select m from MediaAsset m where (m.mediaStatus is null or m.mediaStatus <> com.ondemandmonitoring.media.enums.MediaStatus.REMOVED) and m.deviceAssignment.device.id = :deviceId and m.type = :type order by m.capturedAt desc")
        List<MediaAsset> findByDeviceIdAndTypeOrderByCapturedAtDesc(String deviceId, String type);

}
