package com.ondemandmonitoring.mission.workspace;

import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Transaction-local domain invalidations. No entity or authentication context escapes the write. */
@Component
@RequiredArgsConstructor
@Slf4j
public class MissionWorkspaceEvents {
    public static final Set<String> ALL = Set.of("checklist", "result", "permissions", "media", "corrections");
    private final ApplicationEventPublisher publisher;

    public enum Kind { MISSION_CREATED, PLANNING_CHANGED, ASSIGNMENT_CHANGED, SCHEDULE_CHANGED, DEVICE_CHANGED, REMOVED }
    public record Window(Instant start, Instant end) {}
    public record Planning(Set<Kind> kinds, String orderId, Window before, Window after) {}
    public record Changed(String missionId, Set<String> components, Set<String> previousViewers, Planning planning) {
        public Changed(String id, Set<String> components, Set<String> previous) {
            this(id, components, previous, null);
        }
    }
    public void plan(String id, Kind kind, String orderId, Window before, Window after) {
        if (id == null || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        // The corresponding workspace write has already registered its synchronization.
        TransactionSynchronizationManager.getSynchronizations().stream().filter(Batch.class::isInstance)
                .map(Batch.class::cast).findFirst().ifPresent(batch -> {
                    var prior = batch.plans.get(id);
                    var kinds = EnumSet.of(kind);
                    if (prior != null) kinds.addAll(prior.kinds());
                    batch.plans.put(id, new Planning(Set.copyOf(kinds),
                            orderId != null || prior == null ? orderId : prior.orderId(),
                            prior != null && prior.orderId() != null ? prior.before() : before,
                            orderId != null || prior == null ? after : prior.after()));
                });
    }
    public record Message(UUID eventId, String missionId, List<String> components, Instant occurredAt) {}

    public void changed(String missionId, Set<String> components) { changed(missionId, components, Set.of()); }

    public void changed(String missionId, Set<String> components, Set<String> previousViewers) {
        if (missionId == null || missionId.isBlank()) return;
        if (!ALL.containsAll(components)) throw new IllegalArgumentException("Unknown workspace component");
        // Fail closed outside a write transaction; never send an uncommitted change.
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return;
        var batch = TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Batch.class::isInstance).map(Batch.class::cast).findFirst().orElseGet(() -> {
                    var created = new Batch();
                    TransactionSynchronizationManager.registerSynchronization(created);
                    return created;
                });
        batch.components.computeIfAbsent(missionId, k -> new TreeSet<>()).addAll(components);
        batch.viewers.computeIfAbsent(missionId, k -> new HashSet<>()).addAll(previousViewers);
    }

    private class Batch implements TransactionSynchronization {
        final Map<String, Planning> plans = new HashMap<>();
        final Map<String, Set<String>> components = new LinkedHashMap<>();
        final Map<String, Set<String>> viewers = new HashMap<>();

        @Override public void afterCommit() {
            components.forEach((missionId, changed) -> {
                try {
                    publisher.publishEvent(new Changed(missionId, Set.copyOf(changed), Set.copyOf(viewers.get(missionId)), plans.get(missionId)));
                } catch (RuntimeException failure) {
                    // Delivery is a hint. A broker outage must not turn a committed command into an error.
                    log.warn("Mission workspace notification delivery failed for {}", missionId, failure);
                }
            });
        }
    }
}
