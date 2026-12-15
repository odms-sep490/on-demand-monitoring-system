package com.ondemandmonitoring.devicecheck.service;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.device.domain.Device;
import com.ondemandmonitoring.device.enums.DeviceStatus;

import java.util.EnumSet;

public final class PreflightDeviceAvailability {
    private static final EnumSet<DeviceStatus> ALLOWED =
            EnumSet.of(DeviceStatus.AVAILABLE, DeviceStatus.RESERVED, DeviceStatus.PREFLIGHT);

    private PreflightDeviceAvailability() {}

    public static void requireReady(Device device) {
        if (device == null || !ALLOWED.contains(device.getStatus())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Thiết bị chưa sẵn sàng. Hãy chờ thiết bị được khôi phục hoặc yêu cầu đổi thiết bị.");
        }
    }
}
