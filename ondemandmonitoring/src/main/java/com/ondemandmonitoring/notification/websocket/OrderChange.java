package com.ondemandmonitoring.notification.websocket;

/** Invalidation only. No notes, customer identity, draft or price crosses the socket. */
public record OrderChange(String orderId, Kind kind, String invoiceId) {
    public OrderChange(String orderId, Kind kind) {
        this(orderId, kind, null);
    }

    public static OrderChange payment(String orderId, String invoiceId) {
        return new OrderChange(orderId, Kind.PAYMENT_CHANGED, invoiceId);
    }

    public enum Kind {
        ORDER_SUBMITTED(false), ORDER_UPDATED(false), INFORMATION_SUBMITTED(false),
        ORDER_STATUS_CHANGED(true), INFORMATION_REQUESTED(true),
        QUOTE_PUBLISHED(false), QUOTE_ACCEPTED(true),
        PAYMENT_CHANGED(true), REFUND_CHANGED(false);

        final boolean customer;
        Kind(boolean customer) { this.customer = customer; }
    }
}
