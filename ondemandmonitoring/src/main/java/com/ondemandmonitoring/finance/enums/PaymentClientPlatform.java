package com.ondemandmonitoring.finance.enums;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import java.util.Locale;

/** Identifies the client device channel initiating a payment so VNPAY returns to web or mobile. */
public enum PaymentClientPlatform {
    WEB,
    MOBILE;

    public static PaymentClientPlatform fromNullable(String raw) {
        if (raw == null || raw.isBlank()) {
            return WEB;
        }
        try {
            return PaymentClientPlatform.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new ApiException(
                    ErrorCode.INVALID_REQUEST,
                    "Unsupported payment platform: " + raw + " (expected WEB or MOBILE)");
        }
    }
}
