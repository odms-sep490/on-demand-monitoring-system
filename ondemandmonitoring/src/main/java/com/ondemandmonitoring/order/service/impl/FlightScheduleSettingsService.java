package com.ondemandmonitoring.order.service.impl;

import com.ondemandmonitoring.order.domain.FlightScheduleSettings;
import com.ondemandmonitoring.order.repository.FlightScheduleSettingsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FlightScheduleSettingsService {
    public static final int DEFAULT_NOTICE_DAYS = 7;

    private final FlightScheduleSettingsRepository repository;

    @Transactional(readOnly = true)
    public int minimumNoticeDays() {
        return repository.findById(FlightScheduleSettings.DEFAULT_ID)
                .map(FlightScheduleSettings::getMinimumNoticeDays)
                .orElse(DEFAULT_NOTICE_DAYS);
    }

    @Transactional
    public int updateMinimumNoticeDays(int days) {
        FlightScheduleSettings settings = repository.findById(FlightScheduleSettings.DEFAULT_ID)
                .orElseGet(FlightScheduleSettings::new);
        settings.setMinimumNoticeDays(days);
        return repository.save(settings).getMinimumNoticeDays();
    }
}
