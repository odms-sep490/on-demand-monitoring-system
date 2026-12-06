package com.ondemandmonitoring.finance.gateway;

import com.ondemandmonitoring.finance.enums.PaymentClientPlatform;
import java.math.BigDecimal;

public record PaymentLinkCommand(String transactionReference, BigDecimal amount,
                                 String description, String clientIp,
                                 PaymentClientPlatform platform) {
    public PaymentLinkCommand {
        if (platform == null) {
            platform = PaymentClientPlatform.WEB;
        }
    }

    public PaymentLinkCommand(String transactionReference, BigDecimal amount,
                              String description, String clientIp) {
        this(transactionReference, amount, description, clientIp, PaymentClientPlatform.WEB);
    }
}
