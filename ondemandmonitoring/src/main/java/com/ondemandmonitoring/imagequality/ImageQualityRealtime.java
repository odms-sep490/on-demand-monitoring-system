package com.ondemandmonitoring.imagequality;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Job invalidations for the requester, including customers without internal mission workspace access. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ImageQualityRealtime {
    private final ApplicationEventPublisher publisher;
    private final NamedParameterJdbcTemplate db;
    private final SimpMessagingTemplate messaging;

    public record Changed(UUID checkId, String mediaId, String requestedBy) {}
    public record Message(UUID eventId, UUID checkId, String mediaId, Instant occurredAt) {}

    public void changed(UUID checkId, String mediaId, String requestedBy) {
        publisher.publishEvent(new Changed(checkId, mediaId, requestedBy));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public void notify(Changed event) {
        var message = new Message(UUID.randomUUID(), event.checkId(), event.mediaId(), Instant.now());
        // Only an active requester receives this hint. Every subsequent GET retains normal access checks.
        try {
            for (String subject : db.queryForList("""
                    select distinct i.cognito_sub from user_identities i
                    join users u on u.id=i.user_id join roles r on r.role_id=u.role_id
                    where u.id=:requester and u.is_active and r.is_active
                      and i.cognito_sub is not null and i.cognito_sub<>''
                    """, Map.of("requester", event.requestedBy()), String.class)) {
                try {
                    messaging.convertAndSendToUser(subject, "/queue/image-quality-events", message);
                } catch (RuntimeException failure) {
                    log.warn("Unable to deliver quality invalidation for {}", event.checkId(), failure);
                }
            }
        } catch (RuntimeException failure) {
            log.warn("Unable to resolve quality notification recipient for {}", event.checkId(), failure);
        }
    }
}
