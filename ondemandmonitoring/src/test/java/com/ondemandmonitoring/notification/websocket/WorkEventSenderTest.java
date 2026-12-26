package com.ondemandmonitoring.notification.websocket;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ondemandmonitoring.finance.websocket.CustomerOrderEvent;
import com.ondemandmonitoring.notification.websocket.WorkEventSender.Mode;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.user.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class WorkEventSenderTest {
    final WorkRecipients recipients = mock(WorkRecipients.class);
    final SimpMessagingTemplate broker = mock(SimpMessagingTemplate.class);
    final SimpUserRegistry registry = mock(SimpUserRegistry.class);
    final WorkEventSender sender = new WorkEventSender(recipients, broker, registry, Mode.LIVE, Mode.SHADOW);
    final CustomerOrderEvent quote = new CustomerOrderEvent("QUOTE_APPROVED", "o", "q", null,
            Instant.EPOCH, null, null, 1, "quote");
    final CustomerOrderEvent refund = CustomerOrderEvent.refund("o", "r", "PROCESSING", Instant.EPOCH);

    @BeforeEach void setup() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(recipients.customer("o","u")).thenReturn(new WorkRecipients.Comparison(Set.of("s"), 0));
    }

    @AfterEach void clear() {
        TransactionSynchronizationManager.clear();
    }

    void commit() {
        TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
    }

    @Test void legacyAndShadowUseOnlyTheOriginalQueueAndRejectInvalidRecipients() {
        var legacy = new WorkEventSender(recipients, broker, registry, Mode.LEGACY, Mode.SHADOW);
        when(recipients.customer("o","other")).thenReturn(new WorkRecipients.Comparison(Set.of(),1));
        legacy.enqueue("u", quote);
        legacy.enqueue("u", refund);
        legacy.enqueue("other", quote);
        legacy.enqueue("other", refund);
        legacy.orderChanged(OrderChange.payment("o", "i"));
        verifyNoInteractions(broker);
        commit();
        verify(broker).convertAndSendToUser("s", WorkEventSender.LEGACY, quote);
        verify(broker).convertAndSendToUser("s", WorkEventSender.LEGACY, refund);
        verifyNoMoreInteractions(broker);
        verifyNoInteractions(registry);
    }

    @Test void orderChangesAreOptInCoalescedAndIsolated() {
        var event = new OrderChange("o", OrderChange.Kind.INFORMATION_SUBMITTED);
        sender.orderChanged(event);
        verifyNoInteractions(recipients);
        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        org.springframework.test.util.ReflectionTestUtils.setField(sender, "orders", Mode.LIVE);
        when(recipients.order(event)).thenReturn(Set.of("a","b"));
        doThrow(new IllegalStateException()).when(broker).convertAndSendToUser(eq("a"),eq(WorkEventSender.WORK),any(Object.class));
        sender.orderChanged(event);
        sender.orderChanged(event);
        verifyNoInteractions(broker);
        commit();
        verify(recipients).order(event);
        verify(broker).convertAndSendToUser(eq("b"),eq(WorkEventSender.WORK),
                argThat((Object data) -> data instanceof WorkEventSender.OrderSignal signal
                        && signal.orderId().equals("o") && signal.eventType() == event.kind()));
    }

    @Test void mixedClientsAndMultipleIdentities() {
        var session = mock(SimpSession.class);
        var sub = mock(SimpSubscription.class);
        when(sub.getDestination()).thenReturn("/user/queue/work-events");
        when(session.getSubscriptions()).thenReturn(Set.of(sub));
        var mixed = mock(SimpUser.class);
        var upgraded = mock(SimpUser.class);
        when(mixed.getSessions()).thenReturn(Set.of(session, mock(SimpSession.class)));
        when(upgraded.getSessions()).thenReturn(Set.of(session));
        when(registry.getUser("s")).thenReturn(mixed);
        when(registry.getUser("t")).thenReturn(upgraded);
        when(recipients.customer("o","u")).thenReturn(new WorkRecipients.Comparison(Set.of("s","t"), 1));
        sender.enqueue("u",quote);
        sender.enqueue("u",quote);
        sender.enqueue("u",refund);
        verifyNoInteractions(broker);
        commit();
        verify(broker).convertAndSendToUser("s",WorkEventSender.LEGACY,quote);
        verify(broker).convertAndSendToUser("t",WorkEventSender.WORK,quote);
        verify(broker).convertAndSendToUser("s",WorkEventSender.LEGACY,refund);
        verify(broker).convertAndSendToUser("t",WorkEventSender.LEGACY,refund);
        verifyNoMoreInteractions(broker);
    }

    @Test void failuresDoNotEscapeCommitOrBlockLaterNotifications() {
        doThrow(new IllegalStateException()).when(broker).convertAndSendToUser("s",WorkEventSender.LEGACY,quote);
        when(recipients.customer("o","other")).thenThrow(new IllegalStateException());
        sender.enqueue("other",quote);
        sender.enqueue("u",quote);
        sender.enqueue("u",refund);
        assertDoesNotThrow(this::commit);
        verify(broker).convertAndSendToUser("s",WorkEventSender.LEGACY,refund);
    }

    @Test void noTransactionOrIneligibleOwnerCannotSend() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        sender.enqueue("u",quote);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(recipients.customer("o","other")).thenReturn(new WorkRecipients.Comparison(Set.of(),1));
        sender.enqueue("other",quote);
        commit();
        verifyNoInteractions(broker);
    }
}
