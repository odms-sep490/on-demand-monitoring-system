package com.ondemandmonitoring.refund.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read-only evidence for refunds authorized before contract handling moved offline. */
@Repository
public class LegacyRefundEligibility {
    private final JdbcTemplate jdbc;

    public LegacyRefundEligibility(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean hasApprovedSystemRefund(String orderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from contract_cancellations c
                    join order_contracts oc on oc.id = c.contract_id
                    where c.order_id = ? and c.responsibility = 'SYSTEM'
                      and c.status = 'REFUND_REQUESTED' and oc.status = 'CANCELLED'
                )
                """, Boolean.class, orderId));
    }
}
