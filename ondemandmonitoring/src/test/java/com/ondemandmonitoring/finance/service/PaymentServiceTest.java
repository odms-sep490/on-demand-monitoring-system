package com.ondemandmonitoring.finance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.finance.dto.PaymentResponse;
import com.ondemandmonitoring.finance.enums.PaymentClientPlatform;
import com.ondemandmonitoring.finance.enums.PaymentProvider;
import com.ondemandmonitoring.finance.enums.PaymentStatus;
import com.ondemandmonitoring.finance.enums.PaymentType;
import com.ondemandmonitoring.finance.gateway.PaymentGateway;
import com.ondemandmonitoring.finance.gateway.PaymentLinkCommand;
import com.ondemandmonitoring.finance.gateway.PaymentLinkResult;
import com.ondemandmonitoring.finance.gateway.PaymentQueryCommand;
import com.ondemandmonitoring.finance.gateway.PaymentStatusGateway;
import com.ondemandmonitoring.finance.gateway.VerifiedWebhook;
import com.ondemandmonitoring.finance.record.PaymentReconciliationContext;
import com.ondemandmonitoring.finance.record.PreparedPayment;
import java.math.BigDecimal;
import com.ondemandmonitoring.finance.service.impl.PaymentService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaymentServiceTest {
    private final IPaymentPersistenceService persistence = mock(IPaymentPersistenceService.class);
    private final IPaymentWebhookService webhook = mock(IPaymentWebhookService.class);
    private final PaymentGateway paymentGateway = mock(PaymentGateway.class);
    private final PaymentStatusGateway statusGateway = mock(PaymentStatusGateway.class);
    private final PaymentService service = new PaymentService(
            persistence, webhook, paymentGateway, statusGateway,
            mock(org.springframework.core.env.Environment.class));

    @Test void productionDisablesBothTestPaymentActions() {
        var environment = new org.springframework.mock.env.MockEnvironment();
        environment.setActiveProfiles("prod");
        var testService = new PaymentService(persistence, webhook, paymentGateway, statusGateway, environment);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> testService.completeTestDeposit("i1"))
                .isInstanceOf(com.ondemandmonitoring.common.exception.ApiException.class);
        org.mockito.Mockito.verifyNoInteractions(persistence, webhook, paymentGateway, statusGateway);
    }

    @Test
    void refreshUsesQueryDrAndAppliesVerifiedSuccess() {
        PaymentResponse pending = payment(PaymentStatus.PENDING);
        PaymentResponse success = payment(PaymentStatus.SUCCESS);
        when(persistence.getByReference("123456")).thenReturn(pending, success);
        when(persistence.reconciliationContext("123456")).thenReturn(
                new PaymentReconciliationContext("123456", null, "20261007085000", null));
        VerifiedWebhook verified = new VerifiedWebhook("123456", new BigDecimal("300000"), "VND",
                "14587452", "20261007090000", "00", "00", true);
        when(statusGateway.queryPayment(any(PaymentQueryCommand.class))).thenReturn(verified);

        PaymentResponse result = service.refreshByReference("123456", "127.0.0.1");

        assertThat(result.status()).isEqualTo(PaymentStatus.SUCCESS);
        verify(webhook).process(verified);
    }

    @Test
    void staffRefreshReconcilesEveryPendingPaymentOfTheOrderWithoutTheCustomerOwnershipCheck() {
        when(persistence.pendingReferencesForOrder("o1")).thenReturn(java.util.List.of("123456"));
        when(persistence.getByReferenceForStaff("123456")).thenReturn(payment(PaymentStatus.PENDING), payment(PaymentStatus.SUCCESS));
        when(persistence.reconciliationContextForStaff("123456")).thenReturn(
                new PaymentReconciliationContext("123456", null, "20261007085000", null));
        VerifiedWebhook verified = new VerifiedWebhook("123456", new BigDecimal("300000"), "VND",
                "14587452", "20261007090000", "00", "00", true);
        when(statusGateway.queryPayment(any(PaymentQueryCommand.class))).thenReturn(verified);

        int checked = service.refreshOrderPayments("o1", "127.0.0.1");

        assertThat(checked).isEqualTo(1);
        verify(webhook).process(verified);
        org.mockito.Mockito.verify(persistence, org.mockito.Mockito.never()).getByReference(any());
    }

    @Test
    void staffRefreshWithNothingPendingChecksNothing() {
        when(persistence.pendingReferencesForOrder("o1")).thenReturn(java.util.List.of());
        assertThat(service.refreshOrderPayments("o1", "127.0.0.1")).isZero();
        org.mockito.Mockito.verifyNoInteractions(statusGateway);
    }

    @Test
    void createDepositPassesPlatformAndRefreshesPendingWebUrlForMobile() {
        PaymentResponse existingWeb = new PaymentResponse("p1", "i1", 123456L, PaymentType.DEPOSIT, null,
                new BigDecimal("300000"), "VND", PaymentStatus.PENDING, PaymentProvider.VNPAY,
                "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_ReturnUrl=http%3A%2F%2Flocalhost%3A8080%2Fapi%2Fpayments%2Fvnpay%2Freturn",
                "123456", null, null);
        PaymentResponse updatedMobile = new PaymentResponse("p1", "i1", 123456L, PaymentType.DEPOSIT, null,
                new BigDecimal("300000"), "VND", PaymentStatus.PENDING, PaymentProvider.VNPAY,
                "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_ReturnUrl=http%3A%2F%2Flocalhost%3A8080%2Fapi%2Fpayments%2Fvnpay%2Freturn%2Fmobile",
                "123456", null, null);
        when(persistence.prepareDeposit("i1")).thenReturn(
                new PreparedPayment("p1", "123456", new BigDecimal("300000"), "OMSS DEP 123456", true, existingWeb));
        PaymentLinkResult mobileLink = new PaymentLinkResult(null, updatedMobile.paymentUrl(), "20261007090000");
        when(paymentGateway.createPaymentLink(any(PaymentLinkCommand.class))).thenReturn(mobileLink);
        when(persistence.attachLink("p1", mobileLink)).thenReturn(updatedMobile);

        PaymentResponse result = service.createDeposit("i1", "127.0.0.1", PaymentClientPlatform.MOBILE);

        ArgumentCaptor<PaymentLinkCommand> captor = ArgumentCaptor.forClass(PaymentLinkCommand.class);
        verify(paymentGateway).createPaymentLink(captor.capture());
        assertThat(captor.getValue().platform()).isEqualTo(PaymentClientPlatform.MOBILE);
        assertThat(result.paymentUrl()).contains("%2Fmobile");
    }

    private PaymentResponse payment(PaymentStatus status) {
        return new PaymentResponse("p1", "i1", 123456L, PaymentType.DEPOSIT, null,
                new BigDecimal("300000"), "VND", status, PaymentProvider.VNPAY,
                "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html", "123456", null, null);
    }
}
