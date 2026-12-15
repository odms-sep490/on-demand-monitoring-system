package com.ondemandmonitoring.devicecheck.domain;

import com.ondemandmonitoring.common.entity.BaseEntity;
import com.ondemandmonitoring.devicecheck.enums.DeviceCheckPhase;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "device_check_groups", uniqueConstraints = @UniqueConstraint(columnNames = {"phase", "name"}))
@Getter
@Setter
public class DeviceCheckGroup extends BaseEntity {
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private DeviceCheckPhase phase;

    @Column(nullable = false, length = 80)
    private String name;
}
