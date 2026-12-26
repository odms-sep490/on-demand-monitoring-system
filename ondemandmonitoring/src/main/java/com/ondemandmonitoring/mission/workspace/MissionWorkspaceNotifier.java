package com.ondemandmonitoring.mission.workspace;

import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@RequiredArgsConstructor
@Slf4j
public class MissionWorkspaceNotifier {
    private final NamedParameterJdbcTemplate db;
    private final SimpMessagingTemplate messaging;

    enum Mode { LEGACY, SHADOW, LIVE }
    @org.springframework.beans.factory.annotation.Value("${app.realtime.planning:LEGACY}")
    private Mode planning = Mode.LEGACY;

    public record Update(UUID eventId, String missionId, List<String> components, Instant occurredAt,
                         MissionWorkspaceEvents.Planning planning) {}

    // Recheck current access after commit, including for subsequent media-only writes.
    static final String ACTIVE = """
            select distinct i.cognito_sub, r.code, m.order_id, m.scheduled_start_at, m.scheduled_end_at,
                (m.id is not null and (r.code in ('MANAGER','ADMIN') or a.id is not null)) as allowed
            from user_identities i join users u on u.id=i.user_id join roles r on r.role_id=u.role_id
            left join missions m on m.id=:missionId
            left join mission_staff_assignments a on a.mission_id=m.id and a.staff_id=u.id and a.is_current and a.released_at is null
            where u.is_active and r.is_active and length(trim(i.cognito_sub))>0
              and r.code in ('MANAGER','ADMIN','STAFF')
              and not exists(select 1 from user_identities dup where dup.cognito_sub=i.cognito_sub and dup.user_id<>u.id)
              and (r.code in ('MANAGER','ADMIN') or ((m.status is null or m.status <> 'PLANNING')
                and (a.id is not null or u.id in (:previousViewers))))
            """;

    // Mirrors canViewMission: active managers/admins and active staff with ANY mission
    // assignment, including history. Never include customers or unrelated crew.
    static final String RECIPIENTS = """
            select distinct i.cognito_sub from user_identities i
            join users u on u.id=i.user_id join roles r on r.role_id=u.role_id
            where i.cognito_sub is not null and i.cognito_sub<>'' and u.is_active and r.is_active and (
              (exists(select 1 from missions where id=:missionId)
                and (r.code in ('MANAGER','ADMIN') or (r.code='STAFF' and exists(
                  select 1 from mission_staff_assignments a where a.mission_id=:missionId and a.staff_id=u.id))))
              or u.id in (:previousViewers))
            """;

    @EventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public void notify(MissionWorkspaceEvents.Changed event) {
        var args = new MapSqlParameterSource("missionId", event.missionId())
                .addValue("previousViewers", event.previousViewers().isEmpty() ? List.of("") : event.previousViewers());
        var message = new MissionWorkspaceEvents.Message(UUID.randomUUID(), event.missionId(),
                event.components().stream().sorted().toList(), Instant.now());
        // The comparison query must never suppress delivery to legacy sessions.
        if (planning != Mode.LIVE) {
            for (String subject : db.queryForList(RECIPIENTS, args, String.class)) {
                send(subject, message);
            }
        }
        if (planning != Mode.LEGACY) {
            var targets = db.query(ACTIVE, args, (rs, row) -> {
                var plan = event.planning();
                boolean allowed = rs.getBoolean("allowed");
                if (!allowed) {
                    // No dates, order id or workspace content on revocation.
                    plan = new MissionWorkspaceEvents.Planning(Set.of(MissionWorkspaceEvents.Kind.REMOVED), null, null, null);
                } else if (plan != null) {
                    var start = rs.getTimestamp("scheduled_start_at");
                    var end = rs.getTimestamp("scheduled_end_at");
                    boolean staff = "STAFF".equals(rs.getString("code"));
                    plan = new MissionWorkspaceEvents.Planning(plan.kinds(), staff ? null : rs.getString("order_id"),
                            staff ? null : plan.before(), staff ? null : new MissionWorkspaceEvents.Window(
                                    start == null ? null : start.toInstant(), end == null ? null : end.toInstant()));
                }
                return Map.entry(rs.getString("cognito_sub"), new Update(message.eventId(), message.missionId(),
                        allowed ? message.components() : List.of("permissions"), message.occurredAt(), plan));
            });
            if (planning == Mode.LIVE) {
                targets.forEach(target -> send(target.getKey(), target.getValue()));
                return;
            }
            log.debug("Planning SHADOW eligible={}", targets.size());
        }
    }

    private void send(String subject, Object message) {
        try {
            messaging.convertAndSendToUser(subject, "/queue/mission-events", message);
        } catch (RuntimeException failure) {
            log.warn("Unable to deliver mission workspace invalidation", failure);
        }
    }
}
