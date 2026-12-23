package com.ondemandmonitoring.notification.websocket;

import com.ondemandmonitoring.finance.websocket.CustomerOrderEvent;
import java.time.Instant;
import java.util.UUID;
import java.util.LinkedHashSet;
import org.springframework.context.event.EventListener;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** One logical delivery per event and subject. Legacy sessions retain their existing queue. */
@Slf4j
@Component
public class WorkEventSender {
    public enum Mode { LEGACY, SHADOW, LIVE }
    public static final String WORK = "/queue/work-events";
    static final String LEGACY = "/queue/order-events";
    private final WorkRecipients recipients;
    private final SimpMessagingTemplate broker;
    private final SimpUserRegistry registry;
    private final Mode quotes;
    private final Mode refunds;
    @Value("${app.realtime.orders:LEGACY}")
    private Mode orders = Mode.LEGACY;

    @Value("${app.realtime.payments:LEGACY}")
    private Mode payments = Mode.LEGACY;

    private Mode mode(OrderChange change) {
        return switch (change.kind()) {
            case PAYMENT_CHANGED, REFUND_CHANGED -> payments;
            default -> orders;
        };
    }

    public record OrderSignal(int schemaVersion, UUID eventId, OrderChange.Kind eventType,
                              String orderId, Instant occurredAt, String invoiceId) {}

    public WorkEventSender(WorkRecipients recipients, SimpMessagingTemplate broker, SimpUserRegistry registry,
            @Value("${app.realtime.quotes:LEGACY}") Mode quotes,
            @Value("${app.realtime.refunds:LEGACY}") Mode refunds) {
        this.recipients = recipients;
        this.broker = broker;
        this.registry = registry;
        this.quotes = quotes;
        this.refunds = refunds;
    }

    private record Notice(String customerId, CustomerOrderEvent event, Mode mode) {}

    public void enqueue(String customerId, CustomerOrderEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        batch().notices.add(new Notice(customerId, event, event.refundId() == null ? quotes : refunds));
    }

    @EventListener
    public void orderChanged(OrderChange change) {
        if (mode(change) == Mode.LEGACY || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        batch().changes.add(change);
    }

    private Batch batch() {
        return TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Batch.class::isInstance).map(Batch.class::cast).findFirst().orElseGet(() -> {
                    var created = new Batch();
                    TransactionSynchronizationManager.registerSynchronization(created);
                    return created;
                });
    }

    private class Batch implements TransactionSynchronization {
        final Set<Notice> notices = new LinkedHashSet<>();

        final Set<OrderChange> changes = new LinkedHashSet<>();

        @Override public void afterCommit() {
            for (var change : changes) {
                try {
                    dispatchOrder(change);
                } catch (RuntimeException failure) {
                    log.warn("Order refresh unavailable for {} ({})", change.kind(), failure.getClass().getSimpleName());
                }
            }
            for (var notice : notices) {
                try {
                    dispatch(notice);
                } catch (RuntimeException failure) {
                    log.warn("Work notification unavailable for {} ({})",
                            notice.event.eventType(), failure.getClass().getSimpleName());
                }
            }
        }
    }

    private void dispatchOrder(OrderChange change) {
        var audience = recipients.order(change);
        if (mode(change) == Mode.SHADOW) {
            log.info("Order SHADOW {} eligible={}", change.kind(), audience.size());
            return;
        }
        var signal = new OrderSignal(1, UUID.randomUUID(), change.kind(), change.orderId(), Instant.now(), change.invoiceId());
        for (var subject : audience) {
            try {
                // The legacy broadcast carries no order data. Older sessions still use it.
                broker.convertAndSendToUser(subject, WORK, signal);
            } catch (RuntimeException failure) {
                log.warn("Order refresh failed for {} ({})", change.kind(), failure.getClass().getSimpleName());
            }
        }
    }

    private void dispatch(Notice notice) {
        var event = notice.event;
        var audience = recipients.customer(event.orderId(), notice.customerId);
        if (notice.mode == Mode.SHADOW || audience.excluded() > 0) {
            log.info("Realtime {} {} eligible={} excluded={}", notice.mode, event.eventType(),
                    audience.eligible().size(), audience.excluded());
        }
        var reviewerChange = new OrderChange(event.orderId(), event.refundId() != null
                ? OrderChange.Kind.REFUND_CHANGED : OrderChange.Kind.QUOTE_PUBLISHED);
        if (mode(reviewerChange) != Mode.LEGACY && !audience.eligible().isEmpty()) {
            try {
                dispatchOrder(reviewerChange);
            } catch (RuntimeException failure) {
                log.warn("Reviewer refresh unavailable ({})", failure.getClass().getSimpleName());
            }
        }
        for (String subject : audience.eligible()) {
            try {
                String queue = notice.mode == Mode.LIVE && supportsWork(subject) ? WORK : LEGACY;
                broker.convertAndSendToUser(subject, queue, event);
            } catch (RuntimeException failure) {
                log.warn("Work notification delivery failed for {} ({})",
                        event.eventType(), failure.getClass().getSimpleName());
            }
        }
    }

    // convertAndSendToUser targets all sessions of a subject. During a rolling
    // upgrade a single older tab requires the common legacy destination.
    private boolean supportsWork(String subject) {
        var user = registry.getUser(subject);
        if (user == null) return false;
        var sessions = user.getSessions();
        return !sessions.isEmpty() && sessions.stream().allMatch(session ->
                session.getSubscriptions().stream().anyMatch(s -> ("/user" + WORK).equals(s.getDestination())));
    }
}
