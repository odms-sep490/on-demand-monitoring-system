package com.ondemandmonitoring.finance.websocket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.ondemandmonitoring.finance.event.QuoteApprovedEvent;
import com.ondemandmonitoring.notification.websocket.WorkEventSender;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CustomerOrderNotificationListenerTest {
    private final WorkEventSender sender = mock(WorkEventSender.class);
    private final CustomerOrderNotificationListener listener = new CustomerOrderNotificationListener(sender);

    @Test
    void queuesApprovalForTheOrderCustomer() {
        var occurredAt = Instant.parse("2026-11-02T10:00:00Z");

        listener.notifyQuoteApproved(
                new QuoteApprovedEvent("customer-1", "order-1", "quote-1", occurredAt));

        ArgumentCaptor<CustomerOrderEvent> message = ArgumentCaptor.forClass(CustomerOrderEvent.class);
        verify(sender).enqueue(
                org.mockito.ArgumentMatchers.eq("customer-1"),
                message.capture());
        assertEquals("QUOTE_APPROVED", message.getValue().eventType());
        assertEquals("order-1", message.getValue().orderId());
        assertEquals("quote-1", message.getValue().quoteId());
        assertEquals(occurredAt, message.getValue().occurredAt());
    }
}
