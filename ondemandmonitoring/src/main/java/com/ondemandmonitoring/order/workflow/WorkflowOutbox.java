package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.notification.dto.NotificationItemResponse;
import com.ondemandmonitoring.notification.dto.NotificationType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.notification-enabled"},havingValue="true")
public class WorkflowOutbox {
    public enum Channel { IN_APP, EMAIL }
    public record Delivery(UUID id,String recipient,String orderId,String eventType,long sequence) {}
    /** The transport must deduplicate by delivery.id, including after an expired worker lease. */
    public interface EmailSender { void send(Delivery delivery); }

    private final JdbcTemplate db;
    private final Optional<EmailSender> email;
    private final WorkflowFeatures features;

    public WorkflowOutbox(JdbcTemplate db, Optional<EmailSender> email, WorkflowFeatures features) {
        this.db=db;
        this.email=email;
        this.features=features;
    }

    private boolean ready() {
        return features.read && Boolean.TRUE.equals(db.queryForObject(
                "select to_regclass('odms_workflow_delivery') is not null",Boolean.class));
    }

    @Scheduled(fixedDelayString="${odms.order-v2.outbox-delay-ms:30000}")
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public void dispatch() {
        if (!ready()) return;
        for (Channel channel : Channel.values()) {
            if (channel==Channel.EMAIL && email.isEmpty()) continue;
            for (int i=0;i<20;i++) if (!deliverOne(channel)) break;
        }
    }

    // Claim atomically. No database transaction is held during email transport.
    private boolean deliverOne(Channel channel) {
        var lease = UUID.randomUUID();
        var ids = db.queryForList("""
            with picked as (
              select q.id from order_workflow_outbox q join order_workflow_events e on e.id=q.event_id
              where q.channel=? and q.state in ('PENDING','SENDING') and q.next_attempt_at<=clock_timestamp()
              order by (e.event_type in ('APPOINTMENT_CANCEL','APPOINTMENT_NO_SHOW','APPOINTMENT_DEPART',
                  'APPOINTMENT_INACCESSIBLE','APPOINTMENT_RESCHEDULE','APPOINTMENT_PARTIAL')) desc,q.next_attempt_at,q.id
              limit 1 for update of q skip locked
            )
            update order_workflow_outbox d set state='SENDING',lease_id=?,attempts=attempts+1,
               next_attempt_at=clock_timestamp()+interval '5 minutes'
            from picked where d.id=picked.id returning d.id
            """,UUID.class,channel.name(),lease);
        if (ids.isEmpty()) return false;
        var id=ids.getFirst();
        var rows=db.query("""
            select v.recipient_id,v.order_id,v.event_type,v.sequence_no from odms_workflow_delivery v
            join order_workflows w on w.order_id=v.order_id
            where v.id=? and (v.channel='IN_APP' or
               (w.workflow_version+1=v.sequence_no and w.stage='WAITING_CUSTOMER_RESPONSE'))
            """,(r,i)->new Delivery(id,r.getString(1),r.getString(2),r.getString(3),r.getLong(4)),id);
        if (rows.isEmpty()) {
            db.update("update order_workflow_outbox set state='CANCELLED',lease_id=null where id=? and lease_id=?",id,lease);
            return true;
        }
        try {
            if (channel==Channel.EMAIL) email.orElseThrow().send(rows.getFirst());
        } catch (RuntimeException failure) {
            db.update("""
                update order_workflow_outbox set state=case when attempts>=5 then 'FAILED' else 'PENDING' end,
                    next_attempt_at=clock_timestamp()+interval '1 minute' * power(2,least(attempts-1,4)),
                    lease_id=null where id=? and lease_id=?
                """,id,lease);
            return true;
        }
        db.update("""
            update order_workflow_outbox set state='DELIVERED',delivered_at=clock_timestamp(),lease_id=null
            where id=? and lease_id=?
            """,id,lease);
        return true;
    }

    public List<NotificationItemResponse> inbox(String recipient,int limit) {
        if (!ready()) return List.of();
        return db.query("""
            select d.id,d.order_id,d.reference,case when q.milestone like 'SLA:%' then d.delivered_at else d.occurred_at end,
              case when q.milestone like 'SLA:%' then 'REMINDER' else d.event_type end,d.recipient_role
            from odms_workflow_delivery d join order_workflow_outbox q on q.id=d.id
            where d.recipient_id=? and d.channel='IN_APP' and d.state='DELIVERED'
            order by 4 desc,d.sequence_no desc limit ?
            """,(r,i)->new NotificationItemResponse("workflow:"+r.getString(1),
                switch (r.getString(5)) {
                    case "REQUEST_INFO" -> NotificationType.ORDER_NEEDS_INFO;
                    case "REJECT" -> NotificationType.ORDER_REJECTED;
                    case "CANCEL" -> NotificationType.ORDER_CANCELLED;
                    case "RESPOND" -> NotificationType.ORDER_INFORMATION_SUBMITTED;
                    case "CLAIM" -> NotificationType.ORDER_UNDER_REVIEW;
                    default -> NotificationType.ORDER_WORKFLOW_UPDATED;
                },r.getString(2),null,r.getString(3),r.getTimestamp(4).toInstant()),recipient,limit);
    }
}
