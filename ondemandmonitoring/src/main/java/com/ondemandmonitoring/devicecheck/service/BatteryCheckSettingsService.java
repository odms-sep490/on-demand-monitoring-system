package com.ondemandmonitoring.devicecheck.service;

import com.ondemandmonitoring.devicecheck.domain.BatteryCheckSettings;
import com.ondemandmonitoring.devicecheck.repository.BatteryCheckSettingsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class BatteryCheckSettingsService {
    private final BatteryCheckSettingsRepository repository;

    public BatteryCheckSettings current() {
        return repository.findById("default").orElseGet(BatteryCheckSettings::new);
    }

    @Transactional
    public BatteryCheckSettings update(int preflight, int postflight) {
        var settings = current();
        settings.setPreflightPercent(preflight);
        settings.setPostflightPercent(postflight);
        return repository.save(settings);
    }
}
