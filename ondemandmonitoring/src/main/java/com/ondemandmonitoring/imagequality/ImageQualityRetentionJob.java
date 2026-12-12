package com.ondemandmonitoring.imagequality;

import com.ondemandmonitoring.media.infrastructure.s3.ResultRetentionProperties;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(prefix = "odms.result-retention.cleanup", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class ImageQualityRetentionJob {
    private final NamedParameterJdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ResultRetentionProperties retention;

    // Keep the latest failure visible until a newer check succeeds or access expires.
    // Missing order data alone cannot establish expiry of a successful analysis.
    private static final String CANDIDATES = """
            select q.id
              from image_quality_check q
             where (q.status = 'COMPLETED' and q.result is not null
                    or q.status = 'FAILED' and q.completed_at < now() - interval '7 days'
                       and not exists (select 1 from image_quality_review r where r.check_id = q.id)
                       and not exists (select 1 from image_quality_event e where e.check_id = q.id
                           and e.action not in ('REQUESTED','PROCESSING','RETRY','WORKER_TIMEOUT','FAILED')))
               and (exists (
                   select 1 from drone_media d
                     join missions m on m.id = d.mission_id
                     join orders o on o.id = m.order_id
                    where d.id = q.media_id and m.id = q.mission_id
                      and not exists (select 1 from result_revision_cases c
                                       where c.order_id = o.id and (c.active or c.status = 'OPEN'))
                      and not exists (select 1 from result_review_rounds rr
                                       where rr.order_id = o.id and rr.status in ('OPEN','REVISION_REQUESTED'))
                      and (o.result_expires_at <= now() or q.status = 'FAILED' and exists (
                          select 1 from image_quality_check newer
                           where newer.media_id = q.media_id and newer.mission_id = q.mission_id
                             and newer.profile = q.profile and newer.profile_version = q.profile_version
                             and newer.customer_request = q.customer_request and newer.requested_by = q.requested_by
                             and newer.status = 'COMPLETED' and newer.created_at > q.created_at))
                    for update of o skip locked)
                 or q.status = 'FAILED'
                    and not exists (select 1 from drone_media d where d.id = q.media_id)
                    and not exists (select 1 from missions m where m.id = q.mission_id))
             order by q.completed_at, q.id
             limit :batchSize for update of q skip locked
            """;

    @Scheduled(cron = "${odms.result-retention.cleanup.image-quality-cron:0 0 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    public void run() {
        int batchSize = Math.max(1, retention.getBatchSize());
        int total = 0;
        int count;
        do {
            count = transactions.execute(status -> cleanBatch(batchSize));
            total += count;
        } while (count == batchSize);
        log.info("Image quality retention completed. Checks cleaned={}", total);
    }

    private int cleanBatch(int batchSize) {
        var ids = db.queryForList(CANDIDATES, Map.of("batchSize", batchSize), UUID.class);
        if (ids.isEmpty()) return 0;
        var params = Map.of("ids", ids);
        int cleared = db.update("""
                update image_quality_check set result = null
                 where id in (:ids) and status = 'COMPLETED'
                """, params);
        db.update("""
                delete from image_quality_event e using image_quality_check q
                 where e.check_id = q.id and q.id in (:ids) and q.status = 'FAILED'
                """, params);
        return cleared + db.update("delete from image_quality_check where id in (:ids) and status = 'FAILED'", params);
    }
}
