package com.ondemandmonitoring.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "flight_schedule_settings")
@Getter
@Setter
public class FlightScheduleSettings {
    public static final String DEFAULT_ID = "default";

    @Id
    @Column(length = 36, nullable = false)
    private String id = DEFAULT_ID;

    @Column(name = "minimum_notice_days", nullable = false)
    private int minimumNoticeDays = 7;
}
