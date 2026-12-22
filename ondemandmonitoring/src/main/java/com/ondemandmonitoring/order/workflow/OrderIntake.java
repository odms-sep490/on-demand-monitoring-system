package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.ScopeRepository;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-intake")
@PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.assignment-enabled","odms.order-v2.review-enabled"},havingValue="true")
@RequiredArgsConstructor
public class OrderIntake {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService workflow;
    private final WorkflowFeatures features;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public enum Op { CLAIM, ASSIGN, OFFER, ACCEPT, DECLINE, WITHDRAW, OVERRIDE, CLEAR, CLARIFY, DUPLICATE }
    public enum Group { INFORMATION, AREA, OBJECTS, SERVICES, CHECKLISTS, ACCESS, DUPLICATION }
    public record Input(@NotNull UUID operation,@NotNull Op action,@PositiveOrZero long version,
            @PositiveOrZero long workflowVersion,@NotNull UUID scope,@Size(max=255) String target,
            UUID transfer,@Size(max=500) String reason,@Size(max=7) Set<@NotNull Group> checks,
            @Size(max=255) String related) {
        public Input {
            if(checks!=null && checks.stream().noneMatch(Objects::isNull)) checks=Collections.unmodifiableSet(new TreeSet<>(checks));
        }
    }
    public record Page(List<Map<String,Object>> orders,List<Map<String,Object>> managers,String actor,boolean admin) {}

    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void require(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void permit(boolean ok){if(!ok)throw new ApiException(ErrorCode.ACCESS_DENIED);}
    private Actor actor(){
        var u=users.getCurrentUser();
        if(!workflow.readable() || !features.allows(Action.CLAIM)) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var a=new Actor(u.getId(),u.getRole().getCode());
        permit(a.role()==RoleCode.MANAGER || a.role()==RoleCode.ADMIN);
        return a;
    }

    @GetMapping
    @Transactional(readOnly=true)
    public ApiResponse<Page> queue(@RequestParam(defaultValue="ALL") String filter,@RequestParam(defaultValue="0") int page){
        var a=actor();
        require(page>=0 && page<=10000 && Set.of("ALL","FREE","MINE","INBOX","CUSTOMER","SURVEY","SCOPE","READY",
                "DUE_SOON","OVERDUE","PAUSED","EXTENSION").contains(filter));
        boolean admin=a.role()==RoleCode.ADMIN;
        var rows=db.queryForList("""
            select o.id,coalesce(o.order_code,o.id) code,o.version,w.workflow_version,w.stage,w.request_kind,h.current_id scope,
              o.preferred_date_from,o.preferred_date_to,w.manager_id,u.full_name manager,t.id transfer,
              t.target_id,v.full_name recipient,t.reason,d.due_at,
              case when d.review_at is not null then 'PAUSED' when d.pending then 'EXTENSION'
                when d.due_at<=now() then 'OVERDUE' when d.due_at<=now()+interval '24 hours' then 'DUE_SOON' end urgency,
              case when w.manager_id=? then (select decision||' · '||reason from order_intake_reviews
                where order_id=o.id and scope_id=h.current_id order by created_at desc limit 1) end last_review,
              (select count(*) from order_monitoring_object_versions where revision_id=h.current_id) objects
            from order_workflows w join orders o on o.id=w.order_id join order_scope_heads h on h.order_id=o.id
            left join users u on u.id=w.manager_id
            left join order_manager_transfers t on t.order_id=o.id and t.status='OPEN'
            left join users v on v.id=t.target_id
            left join odms_workflow_deadlines d on d.order_id=w.order_id
            where w.stage<>'FINISHED' and (w.stage='READY_FOR_QUOTATION')=(?='READY')
              and (? or w.manager_id is null or w.manager_id=? or t.target_id=?)
              and case ? when 'FREE' then w.manager_id is null when 'MINE' then w.manager_id=?
               when 'CUSTOMER' then w.stage='WAITING_CUSTOMER_RESPONSE'
               when 'DUE_SOON' then d.review_at is null and not d.pending and d.due_at>now() and d.due_at<=now()+interval '24 hours'
               when 'OVERDUE' then d.review_at is null and not d.pending and d.due_at<=now()
               when 'PAUSED' then d.review_at is not null
               when 'EXTENSION' then d.review_at is null and d.pending
               when 'SURVEY' then w.stage='SURVEY'
               when 'SCOPE' then w.stage in ('SCOPE_CONFIRMATION','SCOPE_PREPARATION')
               when 'INBOX' then t.target_id=? else true end
            order by case when ? in ('DUE_SOON','OVERDUE','PAUSED','EXTENSION') then coalesce(d.review_at,d.due_at) end,
              o.created_at,o.id limit 25 offset ?
            """,a.id(),filter,admin,a.id(),a.id(),filter,a.id(),a.id(),filter,page*25);
        var managers=db.queryForList("""
            select u.id,u.full_name name,count(w.order_id) load from users u join roles r on r.role_id=u.role_id
            left join order_workflows w on w.manager_id=u.id and w.stage not in ('FINISHED','READY_FOR_QUOTATION')
            where r.is_active and u.is_active and r.code='MANAGER' group by u.id,u.full_name order by load,u.full_name,u.id
            """);
        return ApiResponse.ok(new Page(rows,managers,a.id(),admin));
    }

    @GetMapping("/{id}/comparison")
    @Transactional(readOnly=true)
    public ApiResponse<List<Map<String,Object>>> comparison(@PathVariable String id){
        var a=actor();
        permit(a.role()==RoleCode.MANAGER);
        return ApiResponse.ok(db.queryForList("""
            select b.id,coalesce(b.order_code,b.id) code,b.preferred_date_from,b.preferred_date_to,
              ST_Equals(b.target_area,o.target_area) same_area,
              coalesce(b.flight_purpose=o.flight_purpose,false) or exists (
                select 1 from order_scope_heads x join order_object_services xs on xs.revision_id=x.current_id
                join order_object_services ys on ys.service_id=xs.service_id
                join order_scope_heads y on y.current_id=ys.revision_id
                where x.order_id=o.id and y.order_id=b.id) same_purpose
            from orders o join order_workflows w on w.order_id=o.id
            join orders b on b.user_id=o.user_id and b.id<>o.id
            where o.id=? and w.manager_id=? and w.stage='INITIAL_REVIEW'
              and b.order_status not in ('REJECTED','CANCELLED') and ST_Intersects(b.target_area,o.target_area)
            order by (b.preferred_date_from<=o.preferred_date_to and b.preferred_date_to>=o.preferred_date_from) desc nulls last,
              same_area desc,same_purpose desc,b.created_at desc limit 10
            """,id,a.id()));
    }

    @PostMapping("/{id}")
    @Transactional
    public ApiResponse<Boolean> apply(@PathVariable String id,@Valid @RequestBody Input in){
        var a=actor();
        var s=workflow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        String hash=ScopeRepository.digest(in);
        var previous=db.queryForList("select fingerprint from order_intake_commands where order_id=? and actor_id=? and operation_id=?",
                String.class,id,a.id(),in.operation);
        if(!previous.isEmpty()){
            if(!hash.equals(previous.getFirst()))throw conflict();
            return ApiResponse.ok(true);
        }
        permit(active(a.id(),a.role().name()));
        if(s.workflowVersion()!=in.workflowVersion || s.orderVersion()!=in.version ||
                db.queryForList("select order_id from order_scope_heads where order_id=? and current_id=? for share",id,in.scope).isEmpty())
            throw conflict();
        require(s.stage()!=Stage.FINISHED && s.stage()!=Stage.READY_FOR_QUOTATION);
        if(in.action!=Op.CLAIM)require(in.reason!=null&&!in.reason.isBlank());
        db.update("insert into order_intake_commands(order_id,actor_id,operation_id,fingerprint) values(?,?,?,?)",
                id,a.id(),in.operation,hash);
        switch(in.action){
            case CLAIM,ASSIGN -> {
                boolean claim=in.action==Op.CLAIM;
                permit(claim?a.role()==RoleCode.MANAGER:a.role()==RoleCode.ADMIN);
                String next=claim?a.id():in.target;
                require(next!=null && active(next,"MANAGER"));
                workflow.advance(in.operation,new Command(id,in.version,in.workflowVersion,claim?Action.CLAIM:Action.ASSIGN,
                        null,claim?null:next,null,in.reason),null,(locked,c)->assign(id,next,a.id(),in.reason));
            }
            case CLEAR,CLARIFY,DUPLICATE -> initial(s,a,in);
            default -> transfer(s,a,in);
        }
        return ApiResponse.ok(true);
    }

    private boolean active(String id,String role){
        return !db.queryForList("""
            select u.id from users u join roles r on r.role_id=u.role_id where u.is_active and r.is_active
              and u.id=? and r.code=? for share of u,r
            """,id,role).isEmpty();
    }

    private void assign(String id,String manager,String actor,String reason){
        db.update("update order_manager_assignments set ended_at=clock_timestamp() where order_id=? and ended_at is null",id);
        db.update("""
            insert into order_manager_assignments(id,order_id,manager_id,actor_id,reason)
            values(gen_random_uuid(),?,?,?,?)
            """,id,manager,actor,reason);
    }

    private void transfer(State s,Actor a,Input in){
        String id=s.orderId(),next=s.manager();
        require(next!=null);
        boolean owner=next.equals(a.id()) && a.role()==RoleCode.MANAGER;
        var open=db.queryForList("select id,target_id from order_manager_transfers where order_id=? and status='OPEN' for update",id);
        switch(in.action){
            case OFFER -> {
                permit(owner);
                require(in.target!=null && !next.equals(in.target) && active(in.target,"MANAGER"));
                if(!open.isEmpty() || db.update("""
                    insert into order_manager_transfers(id,order_id,assignment_id,target_id,requested_by,reason,status)
                    select ?,order_id,id,?,?,?,'OPEN' from order_manager_assignments
                     where order_id=? and manager_id=? and ended_at is null
                    """,in.operation,in.target,a.id(),in.reason,id,next)!=1)throw conflict();
            }
            case OVERRIDE -> {
                permit(a.role()==RoleCode.ADMIN);
                require(in.target!=null && !next.equals(in.target) && active(in.target,"MANAGER"));
                resolve(id,"OVERRIDDEN",a.id(),in.reason);
                next=in.target;
            }
            case ACCEPT,DECLINE,WITHDRAW -> {
                if(open.isEmpty() || !open.getFirst().get("id").equals(in.transfer))throw conflict();
                permit(in.action==Op.WITHDRAW?owner:a.role()==RoleCode.MANAGER && a.id().equals(open.getFirst().get("target_id")));
                resolve(id,switch(in.action){case ACCEPT->"ACCEPTED";case DECLINE->"DECLINED";default->"WITHDRAWN";},a.id(),in.reason);
                if(in.action==Op.ACCEPT)next=a.id();
            }
            default -> throw conflict();
        }
        if(!next.equals(s.manager()))assign(id,next,a.id(),in.reason);
        internal(s,a,in,next);
    }

    private void resolve(String order,String status,String actor,String reason){
        db.update("""
           update order_manager_transfers set status=?,resolved_by=?,resolution=?,resolved_at=clock_timestamp()
           where order_id=? and status='OPEN'
           """,status,actor,reason,order);
    }

    private void internal(State s,Actor a,Input in,String manager){
        db.update("update orders set version=version+1,updated_at=now() where id=?",s.orderId());
        db.update("update order_workflows set manager_id=?,workflow_version=workflow_version+1 where order_id=?",manager,s.orderId());
        var next=workflow.load(s.orderId(),false).orElseThrow();
        WorkflowHistory.recordEvent(db,s,next,a,in.operation,WorkflowCorrelationFilter.current(),
                "INTAKE_"+in.action,false,in.transfer,in.reason,!manager.equals(s.manager()));
    }

    private void initial(State s,Actor a,Input in){
        permit(a.role()==RoleCode.MANAGER && a.id().equals(s.manager()));
        require(s.stage()==Stage.INITIAL_REVIEW && in.checks!=null);
        if(in.action==Op.CLEAR)require(in.checks.size()==Group.values().length);
        if(in.action==Op.DUPLICATE)require(in.related!=null && !in.checks.contains(Group.DUPLICATION));
        if(in.related!=null)require(comparison(s.orderId()).getData().stream().anyMatch(r->in.related.equals(r.get("id"))));
        db.update("""
            insert into order_intake_reviews(id,order_id,scope_id,actor_id,decision,related_order_id,reason,checks)
            values(?,?,?,?,?,?,?,?::jsonb)
            """,in.operation,s.orderId(),in.scope,a.id(),in.action.name(),in.related,in.reason,JSON.writeValueAsString(in.checks));
        if(in.action!=Op.CLEAR){internal(s,a,in,s.manager());return;}
        workflow.advance(in.operation,new Command(s.orderId(),in.version,in.workflowVersion,Action.COMPLETE_INITIAL,
                null,null,null,in.reason),null,(locked,c)->{
            for(String code:List.of("SITE_ACCESS","PURPOSE"))
                db.update("""
                    insert into order_review_records(id,order_id,criterion_code,criterion_type,result,note,decided_by,decided_at,version,created_at)
                    values(gen_random_uuid()::text,?,?,'MANUAL','PASS',?,?,now(),0,now())
                    on conflict(order_id,criterion_code) do update set result='PASS',note=excluded.note,
                      decided_by=excluded.decided_by,decided_at=now(),version=order_review_records.version+1
                    """,s.orderId(),code,in.reason,a.id());
        });
    }
}
