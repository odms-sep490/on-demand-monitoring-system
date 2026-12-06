package com.ondemandmonitoring.order.repository;

import com.ondemandmonitoring.order.domain.FlightScheduleSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FlightScheduleSettingsRepository extends JpaRepository<FlightScheduleSettings, String> {
}
