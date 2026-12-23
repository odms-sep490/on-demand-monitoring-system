package com.ondemandmonitoring.refund.websocket;

import com.ondemandmonitoring.finance.websocket.CustomerOrderEvent;
import com.ondemandmonitoring.refund.event.RefundStatusChangedEvent;
import com.ondemandmonitoring.notification.websocket.WorkEventSender;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CustomerRefundNotificationListener {
    private final WorkEventSender sender;

    @EventListener
    public void notifyRefundStatus(RefundStatusChangedEvent event) {
        var message = CustomerOrderEvent.refund(event.orderId(), event.refundId(),
                event.status().name(), event.occurredAt());
        sender.enqueue(event.customerId(), message);
    }
}
