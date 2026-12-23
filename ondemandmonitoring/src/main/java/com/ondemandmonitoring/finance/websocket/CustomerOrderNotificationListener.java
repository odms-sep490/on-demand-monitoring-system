package com.ondemandmonitoring.finance.websocket;

import com.ondemandmonitoring.finance.event.QuoteApprovedEvent;
import com.ondemandmonitoring.notification.websocket.WorkEventSender;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CustomerOrderNotificationListener {
    private final WorkEventSender sender;

    @EventListener
    public void notifyQuoteApproved(QuoteApprovedEvent event) {
        CustomerOrderEvent message = CustomerOrderEvent.quote(
                event.orderId(), event.quoteId(), event.approvedAt());
        sender.enqueue(event.customerId(), message);
    }
}
