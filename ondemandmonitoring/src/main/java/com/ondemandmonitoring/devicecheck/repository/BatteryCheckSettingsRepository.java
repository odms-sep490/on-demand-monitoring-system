package com.ondemandmonitoring.devicecheck.repository;

import com.ondemandmonitoring.devicecheck.domain.BatteryCheckSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BatteryCheckSettingsRepository extends JpaRepository<BatteryCheckSettings, String> {}
