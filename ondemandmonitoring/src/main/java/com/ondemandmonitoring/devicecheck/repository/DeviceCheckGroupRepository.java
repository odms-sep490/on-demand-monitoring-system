package com.ondemandmonitoring.devicecheck.repository;

import com.ondemandmonitoring.devicecheck.domain.DeviceCheckGroup;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckPhase;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeviceCheckGroupRepository extends JpaRepository<DeviceCheckGroup, String> {
    List<DeviceCheckGroup> findByPhase(DeviceCheckPhase phase);
}
