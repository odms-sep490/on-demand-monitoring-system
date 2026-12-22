package com.ondemandmonitoring.dashboard.repository;

import com.ondemandmonitoring.dashboard.dto.ManagerDashboardResponse;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** PostgreSQL aggregation read model. Queries return only chart dimensions and measures. */
@Repository
@RequiredArgsConstructor
public class ManagerDashboardAnalyticsRepository {
    private final EntityManager entityManager;

    private static final String CASH_MOVEMENTS = """
            with movements as (
                select p.id, i.order_id, p.payment_type as kind, p.amount, p.paid_at as occurred_at
                from payments p join invoices i on i.id = p.invoice_id
                where p.status in ('SUCCESS', 'REFUNDED')
                  and p.payment_type in ('DEPOSIT', 'MISSION_PAYMENT', 'FINAL_PAYMENT')
                  and p.currency = 'VND' and p.paid_at >= :from and p.paid_at < :to
                union all
                select r.id, r.order_id, 'REFUND', r.refunded_amount, r.completed_at
                from deposit_refunds r
                where r.status = 'COMPLETED' and r.completed_at >= :from and r.completed_at < :to
            )
            """;

    public ManagerDashboardResponse.Finance finance(Instant from, Instant to, String bucket) {
        var cashFlow = rows(CASH_MOVEMENTS + """
                select cast(date_trunc(:bucket, timezone('Asia/Ho_Chi_Minh', occurred_at)) as date),
                       coalesce(sum(amount) filter (where kind <> 'REFUND'), 0),
                       coalesce(sum(amount) filter (where kind = 'REFUND'), 0)
                from movements group by 1 order by 1
                """, from, to, bucket).stream().map(row -> new ManagerDashboardResponse.CashPoint(
                date(row[0]), decimal(row[1]), decimal(row[2]))).toList();
        var recent = rows(CASH_MOVEMENTS + """
                select m.id, m.order_id, o.order_code, m.kind, m.amount,
                       extract(epoch from m.occurred_at) * 1000
                from movements m join orders o on o.id = m.order_id
                order by m.occurred_at desc, m.kind, m.id desc limit 8
                """, from, to, null).stream().map(row -> new ManagerDashboardResponse.Transaction(
                String.valueOf(row[0]), String.valueOf(row[1]),
                row[2] == null ? null : String.valueOf(row[2]), String.valueOf(row[3]),
                decimal(row[4]), Instant.ofEpochMilli(((Number) row[5]).longValue()))).toList();
        return new ManagerDashboardResponse.Finance(cashFlow, recent);
    }

    /** Active field staff (STAFF role). */
    public long countActiveStaff() {
        return ((Number) entityManager.createNativeQuery("""
                select count(*) from users u join roles r on r.role_id = u.role_id
                where r.code = 'STAFF' and u.is_active = true
                """).getSingleResult()).longValue();
    }

    public long countDevices() {
        return ((Number) entityManager.createNativeQuery("select count(*) from devices").getSingleResult())
                .longValue();
    }

    public long countOrders(Instant from, Instant to) {
        return number("select count(*) from orders where created_at >= :from and created_at < :to", from, to).longValue();
    }

    public BigDecimal totalCurrentQuoteValue(Instant from, Instant to) {
        return decimal("""
                select coalesce(sum(q.total_amount), 0)
                from quotes q
                join orders o on o.id = q.order_id
                where o.created_at >= :from and o.created_at < :to
                  and q.checklist_revision = o.checklist_revision
                  and q.quote_version = (select max(q2.quote_version) from quotes q2 where q2.order_id = q.order_id)
                  and q.status in ('APPROVED','ACCEPTED_BY_CUSTOMER')
                """, from, to);
    }

    public List<ManagerDashboardResponse.DistributionPoint> orderStatuses(Instant from, Instant to) {
        return rows("select order_status, count(*) from orders where created_at >= :from and created_at < :to group by order_status order by count(*) desc",
                from, to, null).stream().map(r -> new ManagerDashboardResponse.DistributionPoint(
                String.valueOf(r[0]), ((Number) r[1]).longValue())).toList();
    }

    public List<ManagerDashboardResponse.ServiceDistributionPoint> services(Instant from, Instant to) {
        return rows("""
                select coalesce(s.id,'OBJECT_SERVICES'), coalesce(s.name,'Dịch vụ theo đối tượng'), count(*)
                from orders o left join services s on s.id=o.service_id
                where o.created_at >= :from and o.created_at < :to
                group by s.id, s.name order by count(*) desc, s.name asc
                """, from, to, null).stream().map(r -> new ManagerDashboardResponse.ServiceDistributionPoint(
                String.valueOf(r[0]), String.valueOf(r[1]), ((Number) r[2]).longValue())).toList();
    }

    public List<ManagerDashboardResponse.DistributionPoint> additionalServices(Instant from, Instant to) {
        return rows("""
                select pricing_status, count(*) from order_checklist_items i join orders o on o.id = i.order_id
                where o.created_at >= :from and o.created_at < :to and i.checklist_revision = o.checklist_revision
                  and source_type in ('CUSTOMER_SELECTED','CUSTOMER_CUSTOM')
                group by pricing_status order by count(*) desc
                """, from, to, null).stream().map(r -> new ManagerDashboardResponse.DistributionPoint(
                String.valueOf(r[0]), ((Number) r[1]).longValue())).toList();
    }

    public ManagerDashboardResponse.PriceAdjustmentSummary priceAdjustments(Instant from, Instant to) {
        Object[] r = rows("""
                select count(*) filter (where pricing_status='APPROVED'),
                       count(*) filter (where pricing_status='ADJUSTED_AND_APPROVED')
                from order_checklist_items i join orders o on o.id = i.order_id
                where o.created_at >= :from and o.created_at < :to and i.checklist_revision = o.checklist_revision
                  and source_type in ('CUSTOMER_SELECTED','CUSTOMER_CUSTOM')
                """, from, to, null).getFirst();
        return new ManagerDashboardResponse.PriceAdjustmentSummary(
                ((Number) r[0]).longValue(), ((Number) r[1]).longValue());
    }

    public List<ManagerDashboardResponse.DistributionPoint> missionStatuses() {
        return rows("select status, count(*) from missions group by status order by count(*) desc, status",
                null, null, null).stream().map(r -> new ManagerDashboardResponse.DistributionPoint(
                String.valueOf(r[0]), ((Number) r[1]).longValue())).toList();
    }

    /** Current status of missions created in the selected period; each mission contributes once. */
    public List<ManagerDashboardResponse.MissionTrendPoint> missionTrend(Instant from, Instant to, String bucket) {
        return rows("""
                select date_trunc(:bucket, timezone('Asia/Ho_Chi_Minh', created_at))::date,
                       count(*) filter (where status='COMPLETED'),
                       count(*) filter (where status in ('FAILED', 'FAILED_PREFLIGHT')),
                       count(*) filter (where status not in ('COMPLETED', 'FAILED', 'FAILED_PREFLIGHT', 'CANCELLED')),
                       count(*) filter (where status='CANCELLED')
                from missions
                where created_at >= :from
                  and created_at < :to
                group by 1 order by 1
                """, from, to, bucket).stream().map(r -> new ManagerDashboardResponse.MissionTrendPoint(
                date(r[0]), ((Number) r[1]).longValue(), ((Number) r[2]).longValue(),
                ((Number) r[3]).longValue(), ((Number) r[4]).longValue())).toList();
    }

    /** Same order cohort and current statuses as orderStatuses; each order contributes once. */
    public List<ManagerDashboardResponse.OrderTrendPoint> orderTrend(Instant from, Instant to, String bucket) {
        return rows("""
                select date_trunc(:bucket, timezone('Asia/Ho_Chi_Minh', created_at))::date,
                       count(*) filter (where order_status = 'COMPLETED'),
                       count(*) filter (where order_status not in ('COMPLETED', 'REJECTED', 'CANCELLED')),
                       count(*) filter (where order_status = 'REJECTED'),
                       count(*) filter (where order_status = 'CANCELLED')
                from orders
                where created_at >= :from and created_at < :to
                group by 1 order by 1
                """, from, to, bucket).stream().map(r -> new ManagerDashboardResponse.OrderTrendPoint(
                date(r[0]), ((Number) r[1]).longValue(), ((Number) r[2]).longValue(),
                ((Number) r[3]).longValue(), ((Number) r[4]).longValue())).toList();
    }

    private Number number(String sql, Instant from, Instant to) {
        return (Number) query(sql, from, to, null).getSingleResult();
    }

    private BigDecimal decimal(String sql, Instant from, Instant to) {
        return decimal(query(sql, from, to, null).getSingleResult());
    }

    private BigDecimal decimal(Object value) {
        return value instanceof BigDecimal amount ? amount : new BigDecimal(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> rows(String sql, Instant from, Instant to, String bucket) {
        return query(sql, from, to, bucket).getResultList();
    }

    private jakarta.persistence.Query query(String sql, Instant from, Instant to, String bucket) {
        var query = entityManager.createNativeQuery(sql);
        if (from != null) query.setParameter("from", from);
        if (to != null) query.setParameter("to", to);
        if (bucket != null) query.setParameter("bucket", bucket);
        return query;
    }

    private LocalDate date(Object value) {
        if (value instanceof Date sqlDate) return sqlDate.toLocalDate();
        return LocalDate.parse(String.valueOf(value));
    }
}
