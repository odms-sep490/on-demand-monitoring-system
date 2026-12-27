package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.draft.ScopeRepository;
import tools.jackson.databind.json.JsonMapper;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.order-v2.enabled", havingValue = "true")
public class OrderWorkflowService {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final WorkflowFeatures features;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public boolean readable() {
        return features.read && Boolean.TRUE.equals(db.queryForObject("""
                select to_regclass('order_workflows') is not null
                   and to_regclass('order_workflow_operations') is not null
                   and exists(select from pg_constraint where conrelid=to_regclass('orders')
                              and conname='odms_live_order')
                """, Boolean.class));
    }

    boolean supportsRework(){
        return features.reworkEnabled()&&Boolean.TRUE.equals(db.queryForObject("""
            select to_regclass('odms_pending_rework') is not null and to_regclass('order_scope_rework_archives') is not null
            """,Boolean.class));
    }
    private Actor current() {
        var user = users.getCurrentUser();
        return new Actor(user.getId(), user.getRole().getCode());
    }

    Optional<State> load(String id, boolean lock) {
        String effectiveDue=features.deadlines?"""
                coalesce((select event.due_at from order_deadline_events event
                  where event.order_id=w.order_id and event.workflow_version=coalesce(w.stage_clock_version,w.workflow_version)
                  order by event.revision desc limit 1),w.due_at)
                """:"w.due_at";
        return db.query("""
                SELECT o.id,o.user_id,w.manager_id,o.order_status,w.stage,o.version,w.workflow_version,
                       w.resume_stage,w.request_kind,w.request_id,%s
                FROM orders o JOIN order_workflows w ON w.order_id=o.id
                WHERE o.id=? AND o.service_model='OBJECT_SERVICES' AND o.checklist_model='OBJECT_BASED'
                """.formatted(effectiveDue) + (lock ? " FOR UPDATE OF o,w" : ""), (r,i) -> new State(
                r.getString(1), r.getString(2), r.getString(3), OrderStatus.valueOf(r.getString(4)),
                Stage.valueOf(r.getString(5)), r.getLong(6), r.getLong(7),
                r.getString(8)==null ? null : Stage.valueOf(r.getString(8)),
                r.getString(9)==null ? null : Request.valueOf(r.getString(9)),
                r.getObject(10, UUID.class), r.getTimestamp(11)==null ? null : r.getTimestamp(11).toInstant()), id)
                .stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<View> describe(String id) {
        if (!readable()) return Optional.empty();
        return load(id,false).map(state -> features.filter(view(state,current())));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revisePending(String id,long expectedVersion,UUID operation,Runnable write) {
        var actor=current();
        var before=load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!actor.id().equals(before.customer()) || actor.role()!=com.ondemandmonitoring.role.enumeration.RoleCode.CUSTOMER)
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        if(before.request()==Request.PROPOSAL&&supportsRework()&&before.stage()==Stage.WAITING_CUSTOMER_RESPONSE
                &&before.orderVersion()==expectedVersion&&before.status()==OrderStatus.UNDER_REVIEW){
            var offer=before.requestId();
            if(db.queryForList("select offer_id from odms_pending_rework where order_id=? and offer_id=? and customer_id=?",
                    id,offer,actor.id()).isEmpty())throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
            write.run();
            if(db.update("""
                insert into order_scope_rework_results(offer_id,revision_id)
                select p.id,h.current_id from order_scope_heads h join order_scope_offers p on p.order_id=h.order_id
                join order_submission_receipts t on t.order_id=h.order_id and t.scope_id=h.current_id
                where p.id=? and h.order_id=? and h.current_id<>p.scope_id and t.actor_id=? and t.operation_id=?
                """,offer,id,actor.id(),operation)!=1)throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
            if(db.update("""
                update order_scope_offer_states set state='CHANGES',version=version+1,closed_at=clock_timestamp()
                where offer_id=? and state='OPEN'
                """,offer)!=1)throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
            var schedule=features.deadlines?WorkCalendar.schedule(db,Stage.INITIAL_REVIEW,null):null;
            db.update("""
                update order_workflows set stage='INITIAL_REVIEW',workflow_version=workflow_version+1,entered_at=now(),
                    resume_stage=null,request_id=null,request_kind=null,due_at=?,stage_clock_version=? where order_id=?
                """,schedule==null?null:timestamp(schedule.due()),schedule==null?null:before.workflowVersion()+1,id);
            if(schedule!=null)schedule.save(db,id,before.workflowVersion()+1,Stage.INITIAL_REVIEW);
            var revised=load(id,false).orElseThrow();
            if(revised.orderVersion()!=expectedVersion+1)throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
            WorkflowHistory.recordEvent(db,before,revised,actor,operation,WorkflowCorrelationFilter.current(),
                "CUSTOMER_REVISED",true,offer,null,true);
            return;
        }
        if(before.orderVersion()!=expectedVersion || before.status()!=OrderStatus.PENDING
                || before.stage()!=Stage.SUBMITTED || before.manager()!=null)
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        write.run();
        db.update("update order_workflows set workflow_version=workflow_version+1 where order_id=?",id);
        var after=load(id,false).orElseThrow();
        if(after.orderVersion()!=expectedVersion+1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        WorkflowHistory.append(db,before,after,actor,null,operation,WorkflowCorrelationFilter.current());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void initialize(String id, Instant dueAt, UUID operationId) {
        if (operationId==null) throw new ApiException(ErrorCode.INVALID_REQUEST);
        var actor = current();
        if (actor.role()!=com.ondemandmonitoring.role.enumeration.RoleCode.CUSTOMER)
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        var schedule=features.deadlines?WorkCalendar.schedule(db,Stage.SUBMITTED,dueAt):null;
        if (db.update("""
            INSERT INTO order_workflows(order_id,due_at,stage_clock_version)
            SELECT id,?,? FROM orders WHERE id=? AND user_id=? AND service_model='OBJECT_SERVICES'
             AND checklist_model='OBJECT_BASED' AND order_status='PENDING' AND version=0
            """, timestamp(schedule==null?dueAt:schedule.due()),schedule==null?null:0L,id,actor.id()) != 1)
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        if(schedule!=null)schedule.save(db,id,0,Stage.SUBMITTED);
        WorkflowHistory.append(db,null,load(id,true).orElseThrow(),actor,null,operationId,WorkflowCorrelationFilter.current());
    }

    @Transactional(readOnly = true)
    public java.util.List<WorkflowHistory.Entry> history(String id, Long before) {
        if (before!=null && before<=0) throw new ApiException(ErrorCode.INVALID_REQUEST);
        if (!readable() || !Boolean.TRUE.equals(db.queryForObject(
                "select to_regclass('order_workflow_events') is not null",Boolean.class)))
            throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var actor = current();
        var state = load(id,false).orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        view(state,actor);
        if (actor.role()==com.ondemandmonitoring.role.enumeration.RoleCode.MANAGER && !actor.id().equals(state.manager()))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        return WorkflowHistory.read(db,id,actor,before);
    }

    /** Internal only. A domain handler checks the locked request, evidence and SLA in this transaction. */
    @FunctionalInterface
    public interface Preconditions {
        void verify(State locked, Command command);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public View advance(UUID operationId, Command command, Instant dueAt, Preconditions checks) {
        if (operationId == null || command == null || command.action()==null || checks == null)
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        if (!readable()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var state = load(command.orderId(),true).orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var actor = current();
        // Lock the parent before reading the receipt so simultaneous retries serialize.
        view(state,actor);
        if (actor.role()!=command.action().role) throw new ApiException(ErrorCode.ACCESS_DENIED);
        var hash = ScopeRepository.digest(command);
        var replay = db.query("""
            select request_hash,result from order_workflow_operations
            where order_id=? and actor_id=? and operation_id=? and expires_at>now()
            """, (r,i) -> {
                if (!hash.equals(r.getString(1))) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
                return JSON.readValue(r.getString(2),View.class);
            }, state.orderId(),actor.id(),operationId);
        if (!replay.isEmpty()) return features.filter(replay.getFirst());
        if (!features.allows(command.action())) throw new ApiException(ErrorCode.ACCESS_DENIED);
        var next = next(state,actor,command,dueAt);
        if (command.action()==Action.ASSIGN && db.queryForList("""
            SELECT u.id FROM users u JOIN roles r ON r.role_id=u.role_id
            WHERE u.id=? AND u.is_active AND r.is_active AND r.code='MANAGER' FOR SHARE OF u,r
            """, String.class,command.assignee()).isEmpty()) throw new ApiException(ErrorCode.INVALID_REQUEST);
        checks.verify(state,command);
        var schedule=features.deadlines?WorkCalendar.schedule(db,next.stage(),next.dueAt()):null;
        if(schedule!=null)next=next(state,actor,command,schedule.due());
        boolean done = next.stage()==Stage.FINISHED;
        boolean cancelled = next.status()==OrderStatus.CANCELLED;
        boolean rejected = next.status()==OrderStatus.REJECTED;
        if (db.update("""
            UPDATE orders SET order_status=?,version=version+1,updated_at=now(),
              cancelled_at=CASE WHEN ? THEN now() ELSE cancelled_at END,
              cancellation_reason=CASE WHEN ? THEN 'CUSTOMER_REQUEST' ELSE cancellation_reason END,
              cancellation_note=CASE WHEN ? THEN ? ELSE cancellation_note END,
              reject_reason=CASE WHEN ? THEN ? ELSE reject_reason END
            WHERE id=? AND version=? AND order_status=?
            """,next.status().name(),cancelled,cancelled,cancelled,command.reason(),rejected,command.reason(),
                state.orderId(),state.orderVersion(),state.status().name()) != 1)
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        if (db.update("""
            UPDATE order_workflows SET stage=?,workflow_version=workflow_version+1,manager_id=?,
              entered_at=now(),due_at=?,stage_clock_version=?,resume_stage=?,request_kind=?,request_id=?,
              finished_by=?,finished_at=CASE WHEN ? THEN now() END,finish_reason=?
            WHERE order_id=? AND workflow_version=? AND stage=?
            """,next.stage().name(),next.manager(),timestamp(next.dueAt()),
                schedule==null?null:next.workflowVersion(),
                next.resume()==null ? null : next.resume().name(),next.request()==null ? null : next.request().name(),
                next.requestId(),done ? actor.id() : null,done,done ? command.reason() : null,
                state.orderId(),state.workflowVersion(),state.stage().name()) != 1)
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        if(schedule!=null)schedule.save(db,next.orderId(),next.workflowVersion(),next.stage());
        var result = features.filter(view(next,actor));
        var correlation = WorkflowCorrelationFilter.current();
        WorkflowHistory.append(db,state,next,actor,command,operationId,correlation);
        db.update("""
            delete from order_workflow_operations where order_id=? and actor_id=?
            and expires_at<=now()
            """,state.orderId(),actor.id());
        db.update("""
            insert into order_workflow_operations(order_id,actor_id,operation_id,action,request_hash,correlation_id,result)
            values(?,?,?,?,?,?,?::jsonb)
            """,state.orderId(),actor.id(),operationId,command.action().name(),hash,
                correlation,JSON.writeValueAsString(result));
        return result;
    }

    private boolean hasWorkflowTable() {
        return Boolean.TRUE.equals(db.queryForObject(
                "select to_regclass('order_workflows') is not null", Boolean.class));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void syncReviewStarted(String orderId, String reviewerId) {
        if (reviewerId == null || !hasWorkflowTable()) return;
        db.update("""
            UPDATE order_workflows
            SET stage='INITIAL_REVIEW', workflow_version=workflow_version+1,
                manager_id=coalesce(manager_id, ?), entered_at=greatest(clock_timestamp(), entered_at),
                due_at=null, stage_clock_version=null
            WHERE order_id=? AND stage='SUBMITTED'
            """, reviewerId, orderId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void syncInformationRequested(String orderId, String actorId) {
        if (!hasWorkflowTable()) return;
        db.update("""
            UPDATE order_workflows
            SET stage='WAITING_CUSTOMER_RESPONSE', workflow_version=workflow_version+1,
                manager_id=coalesce(manager_id, ?),
                resume_stage=CASE WHEN stage IN ('INITIAL_REVIEW','FEASIBILITY_REVIEW','SURVEY','SCOPE_PREPARATION')
                  THEN stage ELSE 'INITIAL_REVIEW' END,
                request_kind='INFORMATION', request_id=?,
                entered_at=greatest(clock_timestamp(), entered_at),
                due_at=null, stage_clock_version=null
            WHERE order_id=? AND (manager_id IS NOT NULL OR ? IS NOT NULL)
              AND stage NOT IN ('FINISHED','WAITING_CUSTOMER_RESPONSE','SCOPE_CONFIRMATION','READY_FOR_QUOTATION')
            """, actorId, UUID.randomUUID(), orderId, actorId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void syncInformationSubmitted(String orderId) {
        if (!hasWorkflowTable()) return;
        db.update("""
            UPDATE order_workflows
            SET stage=CASE WHEN resume_stage IN ('INITIAL_REVIEW','FEASIBILITY_REVIEW','SURVEY','SCOPE_PREPARATION')
                  THEN resume_stage ELSE 'INITIAL_REVIEW' END,
                workflow_version=workflow_version+1,
                resume_stage=null, request_kind=null, request_id=null,
                entered_at=greatest(clock_timestamp(), entered_at),
                due_at=null, stage_clock_version=null
            WHERE order_id=? AND stage='WAITING_CUSTOMER_RESPONSE' AND request_kind='INFORMATION'
              AND manager_id IS NOT NULL
            """, orderId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void syncFinished(String orderId, String actorId, String reason) {
        if (actorId == null || !hasWorkflowTable()) return;
        String safeReason = (reason == null || reason.isBlank()) ? "Order closed" : reason.strip();
        if (safeReason.length() > 500) safeReason = safeReason.substring(0, 500);
        db.update("""
            UPDATE order_workflows
            SET stage='FINISHED', workflow_version=workflow_version+1,
                entered_at=t.ts, finished_at=t.ts, finished_by=?, finish_reason=?,
                due_at=null, stage_clock_version=null,
                resume_stage=null, request_kind=null, request_id=null
            FROM (SELECT greatest(clock_timestamp(), entered_at) AS ts FROM order_workflows WHERE order_id=?) t
            WHERE order_workflows.order_id=? AND order_workflows.stage<>'FINISHED'
            """, actorId, safeReason, orderId, orderId);
    }

    private static Timestamp timestamp(Instant instant) {
        return instant==null ? null : Timestamp.from(instant);
    }
}
