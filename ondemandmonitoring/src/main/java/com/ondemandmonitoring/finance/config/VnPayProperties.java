package com.ondemandmonitoring.finance.config;

import com.ondemandmonitoring.finance.enums.PaymentClientPlatform;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "vnpay")
public record VnPayProperties(
        String tmnCode,
        String hashSecret,
        String paymentUrl,
        String queryUrl,
        String returnUrl,
        String mobileReturnUrl,
        String ipnUrl,
        String frontendResultUrl,
        String mobileResultUrl,
        String version,
        String command,
        String orderType,
        String locale,
        int expireMinutes,
        int queryConnectTimeoutMs,
        int queryReadTimeoutMs,
        String mode) {

    @ConstructorBinding
    public VnPayProperties {
        mobileResultUrl = isBlank(mobileResultUrl) ? "odms://payment/result" : mobileResultUrl.trim();
        version = isBlank(version) ? "2.1.0" : version;
        command = isBlank(command) ? "pay" : command;
        orderType = isBlank(orderType) ? "other" : orderType;
        locale = isBlank(locale) ? "vn" : locale;
        if (expireMinutes <= 0 || expireMinutes > 60) expireMinutes = 15;
        if (queryConnectTimeoutMs <= 0) queryConnectTimeoutMs = 3000;
        if (queryReadTimeoutMs <= 0) queryReadTimeoutMs = 5000;
        mode = isBlank(mode) ? "SANDBOX" : mode.trim().toUpperCase(Locale.ROOT);
    }

    public VnPayProperties(String tmnCode, String hashSecret, String paymentUrl, String queryUrl,
            String returnUrl, String ipnUrl, String frontendResultUrl, String version, String command,
            String orderType, String locale, int expireMinutes, int queryConnectTimeoutMs,
            int queryReadTimeoutMs) {
        this(tmnCode, hashSecret, paymentUrl, queryUrl, returnUrl, null, ipnUrl, frontendResultUrl,
                null, version, command, orderType, locale, expireMinutes, queryConnectTimeoutMs,
                queryReadTimeoutMs, "SANDBOX");
    }

    public VnPayProperties(String tmnCode, String hashSecret, String paymentUrl, String queryUrl,
            String returnUrl, String ipnUrl, String frontendResultUrl, String version, String command,
            String orderType, String locale, int expireMinutes, int queryConnectTimeoutMs,
            int queryReadTimeoutMs, String mode) {
        this(tmnCode, hashSecret, paymentUrl, queryUrl, returnUrl, null, ipnUrl, frontendResultUrl,
                null, version, command, orderType, locale, expireMinutes, queryConnectTimeoutMs,
                queryReadTimeoutMs, mode);
    }

    public boolean configured() {
        return !isBlank(tmnCode) && !isBlank(hashSecret) && !isBlank(paymentUrl) && !isBlank(returnUrl);
    }

    public boolean queryConfigured() {
        return configured() && !isBlank(queryUrl);
    }

    /** Returns the VNPAY vnp_ReturnUrl for the requested client device platform. */
    public String effectiveReturnUrl(PaymentClientPlatform platform) {
        if (platform == PaymentClientPlatform.MOBILE) {
            return effectiveMobileReturnUrl();
        }
        return returnUrl;
    }

    /** Uses explicit mobileReturnUrl when configured, or derives /mobile from returnUrl so the host stays consistent. */
    public String effectiveMobileReturnUrl() {
        if (!isBlank(mobileReturnUrl)) {
            return mobileReturnUrl.trim();
        }
        if (isBlank(returnUrl)) {
            return returnUrl;
        }
        String normalized = returnUrl.endsWith("/")
                ? returnUrl.substring(0, returnUrl.length() - 1)
                : returnUrl;
        return normalized.endsWith("/mobile") ? normalized : normalized + "/mobile";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
