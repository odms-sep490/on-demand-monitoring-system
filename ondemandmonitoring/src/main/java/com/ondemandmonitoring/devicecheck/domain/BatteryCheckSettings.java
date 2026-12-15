package com.ondemandmonitoring.devicecheck.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "battery_check_settings")
@Getter
@Setter
public class BatteryCheckSettings {
    @Id
    private String id = "default";

    @Column(nullable = false)
    private int preflightPercent = 90;

    @Column(nullable = false)
    private int postflightPercent = 0;
}
