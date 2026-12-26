package com.ondemandmonitoring.finance.websocket;

import java.time.Instant;

/** Additive wire contract. Keep the original fields for deployed clients. */
public record CustomerOrderEvent(
        String eventType, String orderId, String quoteId, String invoiceId, Instant occurredAt,
        String refundId, String status, int schemaVersion, String eventId) {
    static CustomerOrderEvent quote(String orderId, String quoteId, Instant at) {
        return new CustomerOrderEvent("QUOTE_APPROVED", orderId, quoteId, null, at,
                null, null, 1, "quote:" + orderId + ":" + quoteId + ":" + at);
    }

    public static CustomerOrderEvent refund(String orderId, String refundId, String status, Instant at) {
        return new CustomerOrderEvent("DEPOSIT_REFUND_STATUS_CHANGED", orderId, null, null, at,
                refundId, status, 1, "refund:" + orderId + ":" + refundId + ":" + status + ":" + at);
    }
}
