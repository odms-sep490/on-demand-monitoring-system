package com.ondemandmonitoring.devicecheck.repository;

import com.ondemandmonitoring.devicecheck.domain.PersistedPostDeviceCheck;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PersistedPostDeviceCheckRepository extends JpaRepository<PersistedPostDeviceCheck, String> {

    List<PersistedPostDeviceCheck> findByMissionIdOrderByCreatedAtDesc(String missionId);

    Optional<PersistedPostDeviceCheck> findFirstByMissionIdOrderByCreatedAtDesc(String missionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select run from PersistedPostDeviceCheck run where run.id = :id")
    Optional<PersistedPostDeviceCheck> findByIdForUpdate(@Param("id") String id);

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"mission", "missionDeviceAssignment.device"})
    List<PersistedPostDeviceCheck> findByStatus(com.ondemandmonitoring.devicecheck.enums.DeviceCheckStatus status);
}
