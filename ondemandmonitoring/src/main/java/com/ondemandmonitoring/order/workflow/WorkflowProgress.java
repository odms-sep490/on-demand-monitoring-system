package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-progress")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.progress-enabled"},havingValue="true")
@RequiredArgsConstructor
public class WorkflowProgress {
    private final JdbcTemplate db;
    private final OrderWorkflowService flow;
    private final AuthenticatedUserResolver users;
    public record Summary(long version,int step,String survey,List<UUID> unread){}
    private State participant(String id){
        if(!flow.readable())throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var s=flow.load(id,false).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var user=users.getCurrentUser();
        var role=user.getRole().getCode();
        if(!(role==RoleCode.CUSTOMER&&user.getId().equals(s.customer())||
            role==RoleCode.MANAGER&&user.getId().equals(s.manager())))throw new ApiException(ErrorCode.ACCESS_DENIED);
        return s;
    }
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('CUSTOMER','MANAGER')")
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ApiResponse<Summary> summary(@PathVariable String id){
        var s=participant(id);
        var stage=s.stage()==Stage.WAITING_CUSTOMER_RESPONSE&&s.resume()!=null?s.resume():s.stage();
        int step=s.request()==Request.PROPOSAL?3:switch(stage){
            case SUBMITTED -> 0;
            case INITIAL_REVIEW,FEASIBILITY_REVIEW -> 1;
            case SURVEY -> 2;
            case SCOPE_PREPARATION,SCOPE_CONFIRMATION,WAITING_CUSTOMER_RESPONSE -> 3;
            case READY_FOR_QUOTATION -> 4;
            case FINISHED -> -1;
        };
        var survey=step<3?"":db.queryForObject("""
            select case when bool_and(t.decision='WAIVED') then 'WAIVED'
             when bool_and(t.decision='REUSED') then 'REUSED' else '' end
            from order_survey_targets t where t.case_id=(select c.id from order_survey_cases c
            join order_scope_heads h on h.current_id=c.scope_id where h.order_id=? order by c.created_at desc limit 1)
            """,String.class,id);
        var unread=db.query("""
            select d.id from odms_workflow_delivery d where d.order_id=? and d.recipient_id=?
            and d.channel='IN_APP' and d.state='DELIVERED' and not exists(
                select from order_delivery_reads r where r.delivery_id=d.id)
            order by d.delivered_at desc,d.id limit 30
            """,(r,i)->r.getObject(1,UUID.class),id,users.getCurrentUser().getId());
        return ApiResponse.ok(new Summary(s.workflowVersion(),step,survey,unread));
    }

    @PostMapping("/{id}/read")
    @PreAuthorize("hasAnyRole('CUSTOMER','MANAGER')")
    @Transactional
    public ApiResponse<Integer> mark(@PathVariable String id,@RequestBody List<UUID> deliveries){
        if(deliveries.isEmpty()||deliveries.size()>30||deliveries.stream().anyMatch(Objects::isNull))
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        participant(id);
        return ApiResponse.ok(db.update("""
            insert into order_delivery_reads(delivery_id,recipient_id)
            select id,recipient_id from odms_workflow_delivery where order_id=? and recipient_id=?
            and channel='IN_APP' and state='DELIVERED' and id=any(string_to_array(?,',')::uuid[])
            on conflict do nothing
            """,id,users.getCurrentUser().getId(),String.join(",",deliveries.stream().map(UUID::toString).toList())));
    }

    @GetMapping("/files/expiry-preview")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly=true)
    public ApiResponse<List<Map<String,Object>>> expiry(){
        if(!flow.readable()||users.getCurrentUser().getRole().getCode()!=RoleCode.ADMIN)
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        return ApiResponse.ok(db.queryForList("""
            select kind,count(*) files,sum(size_bytes) bytes from odms_order_expiry_candidates group by kind order by kind
            """));
    }
}
