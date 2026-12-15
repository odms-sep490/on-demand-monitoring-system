package com.ondemandmonitoring.dashboard.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ManagerDashboardAnalyticsRepositoryTest {
    @Test
    void quoteValueUsesOnlyLatestBusinessQuotePerOrder() {
        EntityManager entityManager = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entityManager.createNativeQuery(argThat(sql ->
                sql.contains("max(q2.quote_version)")
                        && sql.contains("APPROVED")
                        && sql.contains("ACCEPTED_BY_CUSTOMER")))).thenReturn(query);
        when(query.setParameter(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(query);
        when(query.getSingleResult()).thenReturn(new BigDecimal("3500000"));

        var repository = new ManagerDashboardAnalyticsRepository(entityManager);
        var total = repository.totalCurrentQuoteValue(
                Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-11-01T00:00:00Z"));

        assertThat(total).isEqualByComparingTo("3500000");
        verify(entityManager).createNativeQuery(argThat(sql -> sql.contains("q.quote_version =")));
    }
    @Test
    void missionTrendIncludesUnfinishedMissionsInTheSameCreationDateCohort() {
        EntityManager entityManager = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entityManager.createNativeQuery(org.mockito.ArgumentMatchers.anyString())).thenReturn(query);
        when(query.setParameter(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(query);
        when(query.getResultList()).thenReturn(java.util.Collections.singletonList(
                new Object[] {java.sql.Date.valueOf("2026-12-04"), 2L, 1L, 3L, 1L}));
        Instant from = Instant.parse("2026-12-03T17:00:00Z");
        Instant to = Instant.parse("2026-12-04T17:00:00Z");

        var points = new ManagerDashboardAnalyticsRepository(entityManager).missionTrend(from, to, "day");

        assertThat(points).singleElement().satisfies(point -> {
            assertThat(point.periodStart()).isEqualTo(java.time.LocalDate.of(2026, 12, 4));
            assertThat(point.completed()).isEqualTo(2);
            assertThat(point.failed()).isEqualTo(1);
            assertThat(point.incomplete()).isEqualTo(3);
            assertThat(point.cancelled()).isEqualTo(1);
        });
        verify(query).setParameter("from", from);
        verify(query).setParameter("to", to);
        verify(query).setParameter("bucket", "day");
        verify(entityManager).createNativeQuery(argThat(sql ->
                sql.contains("timezone('Asia/Ho_Chi_Minh', created_at)")
                        && sql.contains("created_at >= :from")
                        && sql.contains("created_at < :to")
                        && sql.contains("count(*) filter (where status='CANCELLED')")
                        && !sql.contains("status <> 'CANCELLED'")
                        && sql.contains("status not in ('COMPLETED', 'FAILED', 'FAILED_PREFLIGHT', 'CANCELLED')")
                        && !sql.contains("updated_at")));
    }
    @Test
    void orderTrendCountsOrdersWithoutJoiningTheirMissions() {
        EntityManager entityManager = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(entityManager.createNativeQuery(org.mockito.ArgumentMatchers.anyString())).thenReturn(query);
        when(query.setParameter(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(query);
        when(query.getResultList()).thenReturn(java.util.Collections.singletonList(
                new Object[] {java.sql.Date.valueOf("2026-12-04"), 3L, 2L, 1L, 1L}));

        var points = new ManagerDashboardAnalyticsRepository(entityManager).orderTrend(
                Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-07T00:00:00Z"), "day");

        assertThat(points).singleElement().satisfies(point -> {
            assertThat(point.completed()).isEqualTo(3);
            assertThat(point.incomplete()).isEqualTo(2);
            assertThat(point.rejected()).isEqualTo(1);
            assertThat(point.cancelled()).isEqualTo(1);
        });
        verify(entityManager).createNativeQuery(argThat(sql ->
                sql.contains("from orders") && !sql.contains("missions")
                        && sql.contains("created_at >= :from and created_at < :to")
                        && sql.contains("order_status not in ('COMPLETED', 'REJECTED', 'CANCELLED')")));
    }
}
