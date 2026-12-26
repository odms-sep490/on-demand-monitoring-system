package com.ondemandmonitoring.notification.websocket;

import java.util.HashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Re-read ownership after commit. Reject stale events and ambiguous identity mappings. */
@Component
@RequiredArgsConstructor
public class WorkRecipients {
    private final JdbcTemplate db;

    // review_by is a reviewer, not an assignment. The shared inbox owns unreviewed
    // orders. If the reviewer is no longer an active manager, route back to intake.
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Set<String> order(OrderChange change) {
        return Set.copyOf(db.queryForList("""
                select distinct i.cognito_sub
                from orders o join users u on u.is_active
                join roles r on r.role_id=u.role_id and r.is_active
                join user_identities i on i.user_id=u.id
                where o.id=? and length(trim(i.cognito_sub))>0
                  and (not ? or exists(select 1 from invoices inv where inv.id=? and inv.order_id=o.id))
                  and not exists(select 1 from user_identities other
                      where other.cognito_sub=i.cognito_sub and other.user_id<>u.id)
                  and ((? and r.code='CUSTOMER' and u.id=o.user_id)
                    or (r.code='MANAGER' and (u.id=o.review_by or not exists (
                      select 1 from users reviewer join roles rr on rr.role_id=reviewer.role_id
                      where reviewer.id=o.review_by and reviewer.is_active and rr.is_active and rr.code='MANAGER'
                    ))))
                """, String.class, change.orderId(), change.kind() == OrderChange.Kind.PAYMENT_CHANGED,
                change.invoiceId(), change.kind().customer));
    }

    public record Comparison(Set<String> eligible, int excluded) {}

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Comparison customer(String orderId, String customerId) {
        var candidates = new HashSet<String>();
        var eligible = new HashSet<String>();
        db.query("""
                select distinct i.cognito_sub,
                    (u.is_active and r.is_active and r.code='CUSTOMER'
                     and exists(select 1 from orders o where o.id=? and o.user_id=u.id)
                     and not exists(select 1 from user_identities other
                         where other.cognito_sub=i.cognito_sub and other.user_id<>u.id)) as allowed
                from user_identities i join users u on u.id=i.user_id
                join roles r on r.role_id=u.role_id
                where u.id=? and length(trim(i.cognito_sub))>0
                """, rs -> {
            String subject = rs.getString(1);
            candidates.add(subject);
            if (rs.getBoolean(2)) eligible.add(subject);
        }, orderId, customerId);
        return new Comparison(Set.copyOf(eligible), candidates.size() - eligible.size());
    }
}
