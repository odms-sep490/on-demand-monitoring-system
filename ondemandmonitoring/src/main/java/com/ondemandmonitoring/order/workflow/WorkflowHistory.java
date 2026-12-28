package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.role.enumeration.RoleCode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

/** The public projection deliberately has no actor, operation, request, note or audit payload. */
public final class WorkflowHistory {
    private WorkflowHistory() {}

    public record Entry(long sequence, String eventType, String stage, String status, Instant occurredAt,
                        UUID scopeRevisionId, long checklistRevision) {}

    static List<Entry> read(JdbcTemplate db, String orderId, Actor actor, Long before) {
        return db.query("""
            select e.sequence_no,e.event_type,e.stage,e.order_status,e.occurred_at,e.scope_revision_id,e.checklist_revision
            from order_workflow_events e join order_workflows w using(order_id)
            join orders o on o.id=e.order_id
            where e.order_id=? and e.sequence_no < ? and (
              ?='ADMIN' or (?='MANAGER' and w.manager_id=?) or
              (?='CUSTOMER' and o.user_id=? and e.visibility='PUBLISHED'))
            order by e.sequence_no desc limit 30
            """, (r,i) -> new Entry(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),
                r.getTimestamp(5).toInstant(),r.getObject(6,UUID.class),r.getLong(7)),
                orderId,before==null ? Long.MAX_VALUE : before,actor.role().name(),actor.role().name(),actor.id(),
                actor.role().name(),actor.id());
    }

    static void append(JdbcTemplate db, State previous, State state, Actor actor, Command command,
                       UUID operation, UUID correlation) {
        String type = command==null ? (previous==null ? "SUBMITTED" : "CUSTOMER_REVISED") : command.action().name();
        boolean published = command==null || switch (command.action()) {
            case COMPLETE_INITIAL, WAIVE_SURVEY, REUSE_SURVEY, REASSESS -> false;
            default -> true;
        };
        recordEvent(db,previous,state,actor,operation,correlation,type,published,
                command==null ? null : command.requestId(),command==null ? null : command.reason(),command!=null);
    }

    static void recordEvent(JdbcTemplate db, State previous, State state, Actor actor, UUID operation,
                            UUID correlation,String type,boolean published,UUID request,String note,boolean notify) {
        UUID event=UUID.randomUUID();
        int inserted = db.update("""
            insert into order_workflow_events(id,order_id,sequence_no,order_version,event_type,visibility,
                stage,order_status,scope_revision_id,checklist_revision)
            select ?,o.id,w.workflow_version+1,o.version,?,?,w.stage,o.order_status,h.current_id,o.checklist_revision
            from orders o join order_workflows w on w.order_id=o.id join order_scope_heads h on h.order_id=o.id
            where o.id=? and o.version=? and w.workflow_version=?
            """, event,type,published ? "PUBLISHED" : "INTERNAL",state.orderId(),state.orderVersion(),state.workflowVersion());
        if (inserted!=1) throw new IllegalStateException("Workflow event requires the current scope");
        db.update("""
            insert into order_workflow_audit(event_id,actor_id,actor_role,operation_id,correlation_id,
                previous_stage,previous_status,request_id,internal_note) values(?,?,?,?,?,?,?,?,?)
            """,event,actor.id(),actor.role().name(),operation,correlation,
                previous==null ? null : previous.stage().name(),previous==null ? null : previous.status().name(),
                request,note);

        if (!notify) return;
        if (published && !actor.id().equals(state.customer())) {
            enqueue(db,event,state.customer(),RoleCode.CUSTOMER,"IN_APP");
            if (state.dueAt()!=null && state.stage()==Stage.WAITING_CUSTOMER_RESPONSE)
                enqueue(db,event,state.customer(),RoleCode.CUSTOMER,"EMAIL");
        }
        if (state.manager()!=null && !actor.id().equals(state.manager()))
            enqueue(db,event,state.manager(),RoleCode.MANAGER,"IN_APP");
    }

    private static void enqueue(JdbcTemplate db, UUID event, String recipient, RoleCode role, String channel) {
        db.update("""
            insert into order_workflow_outbox(event_id,recipient_id,recipient_role,channel,milestone)
            values(?,?,?,?,'PUBLISHED')
            """,event,recipient,role.name(),channel);
    }
}
