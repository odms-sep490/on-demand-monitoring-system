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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-progress/lifecycle")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.lifecycle-enabled"},havingValue="true")
@RequiredArgsConstructor
public class OrderLifecycle {
    private final JdbcTemplate db;
    private final WorkflowFeatures flags;
    private final OrderWorkflowService flow;
    private final AuthenticatedUserResolver users;

    public record Policy(boolean retention,boolean autoClosure,@Min(7) @Max(90) int graceDays){}
    public record Preview(long revision,Policy current,boolean cleanupAvailable,boolean closureAvailable,
                          int files,int orders,String token){}
    public record Approval(@Valid @NotNull Policy policy,@NotBlank String token,@NotBlank @Size(max=500) String reason){}
    private static final String REASON="Đã quá hạn phản hồi đề xuất sau thời gian gia hạn theo chính sách.";

    private boolean enabled(){return flags.autoClosure&&flags.allows(Action.WITHDRAW_PROPOSAL);}
    private String admin(){
        var u=users.getCurrentUser();
        if(!flow.readable()||u.getRole().getCode()!=RoleCode.ADMIN||db.queryForList("""
            select u.id from users u join roles r on r.role_id=u.role_id where u.id=? and u.is_active
            and r.is_active and r.code='ADMIN' for share of u,r
            """,u.getId()).isEmpty())throw new ApiException(ErrorCode.ACCESS_DENIED);
        return u.getId();
    }
    private Preview inspect(Policy next,String actor){
        long revision=db.queryForObject("select coalesce(max(revision),0) from order_lifecycle_policies",Long.class);
        var current=db.query("select retention,auto_closure,grace_days from odms_lifecycle_policy",
            (r,i)->new Policy(r.getBoolean(1),r.getBoolean(2),r.getInt(3))).stream().findFirst().orElse(new Policy(false,false,14));
        var files=db.queryForList("select id from odms_order_expiry_candidates order by expires_at,id limit 25",UUID.class);
        var orders=db.queryForList("""
            select request_id from odms_unanswered_proposals where greatest(due_at,read_at)<now()-make_interval(days=>?)
            order by due_at,order_id limit 20
            """,UUID.class,next.graceDays);
        return new Preview(revision,current,flags.retentionEnabled(),enabled(),files.size(),orders.size(),
            ScopeRepository.digest(List.of(actor,revision,next,files,orders)));
    }
    @PostMapping("/preview")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<Preview> preview(@Valid @RequestBody Policy next){
        return ApiResponse.ok(inspect(next,admin()));
    }
    @PostMapping("/approve")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<Preview> approve(@Valid @RequestBody Approval input){
        var actor=admin();
        db.execute("lock table order_lifecycle_policies in share row exclusive mode");
        var next=input.policy;
        if((next.retention&&!flags.retentionEnabled())||(next.autoClosure&&!enabled()))throw new ApiException(ErrorCode.ACCESS_DENIED);
        var check=inspect(next,actor);
        if(!check.token.equals(input.token))throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        db.update("""
            insert into order_lifecycle_policies(revision,actor_id,effective_at,retention,auto_closure,grace_days,reason)
            values(?,?,now(),?,?,?,?)
            """,check.revision+1,actor,next.retention,next.autoClosure,next.graceDays,input.reason.strip());
        return ApiResponse.ok(inspect(next,actor));
    }
    @Scheduled(cron="0 40 3 * * *",zone="Asia/Ho_Chi_Minh")
    @Transactional
    public void expire(){
        if(!enabled()||!flow.readable())return;
        db.execute("lock table order_lifecycle_policies in share mode");
        var ids=db.queryForList("""
            select a.order_id from odms_unanswered_proposals a join orders o on o.id=a.order_id
            join order_workflows w on w.order_id=o.id cross join odms_lifecycle_policy p
            where p.auto_closure and greatest(a.due_at,a.read_at,p.effective_at)<now()-make_interval(days=>p.grace_days)
            order by a.due_at,a.order_id limit 20 for update of o,w skip locked
            """,String.class);
        for(var id:ids){
            var before=flow.load(id,true).orElseThrow();
            var policy=db.queryForList("""
                select p.actor_id,p.revision from odms_unanswered_proposals a cross join odms_lifecycle_policy p
                where a.order_id=? and a.workflow_version=? and p.auto_closure
                and greatest(a.due_at,a.read_at,p.effective_at)<now()-make_interval(days=>p.grace_days)
                """,id,before.workflowVersion());
            if(policy.isEmpty())continue;
            var actor=new Actor((String)policy.getFirst().get("actor_id"),RoleCode.ADMIN);
            db.update("""
                update orders set order_status='REJECTED',reject_reason=?,version=version+1,updated_at=now() where id=?
                """,REASON,id);
            db.update("""
                update order_workflows set stage='FINISHED',workflow_version=workflow_version+1,request_kind=null,
                request_id=null,resume_stage=null,due_at=null,stage_clock_version=null,entered_at=now(),
                finished_at=now(),finished_by=?,finish_reason=? where order_id=?
                """,actor.id(),REASON,id);
            db.update("""
                update order_scope_offer_states set state='WITHDRAWN',reason=?,version=version+1,closed_at=now() where offer_id=?
                """,REASON,before.requestId());
            db.update("""
                insert into order_workflow_closures(order_id,scope_id,actor_id,action,reason,internal_note)
                select order_id,current_id,?,'REJECT',?,'AUTO_CLOSURE' from order_scope_heads where order_id=?
                """,actor.id(),REASON,id);
            db.update("insert into order_lifecycle_audit values('TIMEOUT',?,?,clock_timestamp())",id,policy.getFirst().get("revision"));
            WorkflowHistory.recordEvent(db,before,flow.load(id,false).orElseThrow(),actor,UUID.randomUUID(),
                UUID.randomUUID(),"AUTO_CLOSURE",true,before.requestId(),REASON,true);
        }
    }
}
