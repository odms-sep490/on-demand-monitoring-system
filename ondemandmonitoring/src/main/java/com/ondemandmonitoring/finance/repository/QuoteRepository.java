package com.ondemandmonitoring.finance.repository;

import com.ondemandmonitoring.finance.domain.Quote;
import com.ondemandmonitoring.finance.enums.QuoteStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;

public interface QuoteRepository extends JpaRepository<Quote, String> {
    @Query("select distinct q from Quote q left join fetch q.items where q.order.id=:orderId order by q.quoteVersion desc")
    List<Quote> findHistory(@Param("orderId") String orderId);

    @Query("select q from Quote q where q.order.id in :orderIds and q.status in :statuses order by q.quoteVersion desc")
    List<Quote> findGuidanceQuotesForOrders(@Param("orderIds") Collection<String> orderIds,
            @Param("statuses") Collection<QuoteStatus> statuses);

    Optional<Quote> findFirstByOrderIdAndStatusInOrderByQuoteVersionDesc(String orderId, Collection<QuoteStatus> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from Quote q left join fetch q.items where q.id=:id")
    Optional<Quote> findByIdForUpdate(@Param("id") String id);

    int countByOrderId(String orderId);

    long countByStatus(QuoteStatus status);

    @Query("select q.id from Quote q where q.status='APPROVED' and q.expiresAt is not null and q.expiresAt <= :now order by q.expiresAt, q.id")
    List<String> findExpiredApprovedIds(@Param("now") Instant now, Pageable pageable);

    @EntityGraph(attributePaths = "order")
    List<Quote> findByStatusInOrderByUpdatedAtDesc(Collection<QuoteStatus> statuses, Pageable pageable);
    @Query("""
            select count(q) from Quote q where q.status = :status
              and q.order.orderStatus not in ('COMPLETED','CANCELLED','REJECTED')
              and q.checklistRevision = q.order.checklistRevision
              and q.quoteVersion = (select max(q2.quoteVersion) from Quote q2 where q2.order = q.order)
              and (q.expiresAt is null or q.expiresAt > :now)
            """)
    long countCurrentDashboardQuotes(@Param("status") QuoteStatus status, @Param("now") Instant now);

    @EntityGraph(attributePaths = "order")
    @Query("""
            select q from Quote q where q.status = :status
              and q.order.orderStatus not in ('COMPLETED','CANCELLED','REJECTED')
              and q.checklistRevision = q.order.checklistRevision
              and q.quoteVersion = (select max(q2.quoteVersion) from Quote q2 where q2.order = q.order)
              and (q.expiresAt is null or q.expiresAt > :now)
            order by q.updatedAt asc, q.id
            """)
    List<Quote> findCurrentDashboardQuotes(@Param("status") QuoteStatus status, @Param("now") Instant now, Pageable pageable);

    @EntityGraph(attributePaths = "order")
    List<Quote> findByStatusInAndUpdatedAtGreaterThanEqualAndUpdatedAtLessThanOrderByUpdatedAtDesc(
            Collection<QuoteStatus> statuses, Instant from, Instant to, Pageable pageable);
}
