package com.ondemandmonitoring.finance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.finance.config.VnPayProperties;
import com.ondemandmonitoring.finance.enums.PaymentClientPlatform;
import com.ondemandmonitoring.finance.gateway.VerifiedWebhook;
import com.ondemandmonitoring.finance.service.impl.VnPayCallbackService;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VnPayCallbackServiceTest {
    private final IPaymentService paymentService = mock(IPaymentService.class);
    private final VnPayProperties properties = new VnPayProperties(
            "TESTCODE", "secret", "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html",
            "https://sandbox.vnpayment.vn/merchant_webapi/api/transaction",
            "http://localhost:8080/api/payments/vnpay/return",
            null,
            "http://localhost:8080/api/payments/vnpay/ipn",
            "http://localhost:5173/#payment/result",
            "odms://payment/result",
            "2.1.0", "pay", "other", "vn", 15, 3000, 5000, "SANDBOX");
    private final VnPayCallbackService service = new VnPayCallbackService(paymentService, properties);

    @Test
    void webReturnRedirectsToFrontendResultAndCancelUrls() {
        when(paymentService.processVerifiedVnPayReturn(anyMap())).thenReturn(
                new VerifiedWebhook("123456", new BigDecimal("300000"), "VND", "999", "20261203100000", "00", "00", true));
        assertThat(service.buildReturnRedirect(Map.of()))
                .isEqualTo("http://localhost:5173/#payment/result?transactionReference=123456");

        when(paymentService.processVerifiedVnPayReturn(anyMap())).thenReturn(
                new VerifiedWebhook("123456", new BigDecimal("300000"), "VND", "999", "20261203100000", "24", "02", false));
        assertThat(service.buildReturnRedirect(Map.of()))
                .isEqualTo("http://localhost:5173/#payment/cancel?transactionReference=123456");
    }

    @Test
    void mobileReturnRedirectsBackToAppSchemeForSuccessCancelAndErrors() {
        when(paymentService.processVerifiedVnPayReturn(anyMap())).thenReturn(
                new VerifiedWebhook("123456", new BigDecimal("300000"), "VND", "999", "20261203100000", "00", "00", true));
        assertThat(service.buildReturnRedirect(Map.of(), PaymentClientPlatform.MOBILE))
                .isEqualTo("odms://payment/result?transactionReference=123456&status=success");

        when(paymentService.processVerifiedVnPayReturn(anyMap())).thenReturn(
                new VerifiedWebhook("123456", new BigDecimal("300000"), "VND", "999", "20261203100000", "24", "02", false));
        assertThat(service.buildReturnRedirect(Map.of(), PaymentClientPlatform.MOBILE))
                .isEqualTo("odms://payment/cancel?transactionReference=123456&status=cancel");

        when(paymentService.processVerifiedVnPayReturn(anyMap()))
                .thenThrow(new ApiException(ErrorCode.PAYMENT_WEBHOOK_INVALID, "Invalid signature"));
        assertThat(service.buildReturnRedirect(Map.of(), PaymentClientPlatform.MOBILE))
                .isEqualTo("odms://payment/result?error=invalid-signature&status=error");
    }
}
