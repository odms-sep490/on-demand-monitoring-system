package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.draft.OrderDraftService;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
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
@RequestMapping("/api/order-closure/{id}")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.closure-enabled"},havingValue="true")
@PreAuthorize("hasAnyRole('CUSTOMER','MANAGER','ADMIN')")
@RequiredArgsConstructor
public class OrderClosure {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService flow;
    private final WorkflowFeatures flags;
    private final OrderDraftService drafts;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public record End(long version,@NotNull UUID scope,@NotBlank @Size(max=500) String reason,@NotNull @Size(max=500) String internal,
                      @NotNull UUID operation,boolean confirmed){}
    public record Copy(@NotNull UUID scope,@NotNull @Size(max=50) List<@NotNull UUID> objects){}
    public record Page(UUID scope,long version,boolean finished,boolean allowed,boolean visit,boolean departed,String stop,
                       boolean coordinated,String reason,List<Map<String,Object>> objects){}
    private record Context(State state,Actor actor,UUID scope,UUID survey,SurveyVisits.Booking booking){}
    private static ApiException stale(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void check(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void permit(boolean ok){if(!ok)throw new ApiException(ErrorCode.ACCESS_DENIED);}
    private Context context(String id){
        if(!flow.readable())throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var s=flow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var u=users.getCurrentUser();
        var actor=new Actor(u.getId(),u.getRole().getCode());
        permit(switch(actor.role()){
            case CUSTOMER->actor.id().equals(s.customer());
            case MANAGER->actor.id().equals(s.manager());
            case ADMIN->true;
            default->false;
        });
        permit(!db.queryForList("select u.id from users u join roles r on u.role_id=r.role_id where u.id=? and r.code=? and u.is_active and r.is_active for share of u,r",
            actor.id(),actor.role().name()).isEmpty());
        var scope=db.queryForObject("select current_id from order_scope_heads where order_id=? for share",UUID.class,id);
        var survey=db.queryForList("select id from order_survey_cases where scope_id=? order by created_at desc limit 1",UUID.class,scope)
            .stream().findFirst().orElse(null);
        return new Context(s,actor,scope,survey,survey==null?null:SurveyVisits.booking(db,survey));
    }
    private Page summary(Context c){
        var s=c.state;
        boolean finished=s.stage()==Stage.FINISHED;
        boolean customer=c.actor.role()==RoleCode.CUSTOMER;
        var action=customer?Action.CANCEL:Action.REJECT;
        var row=db.queryForMap("""
            select (select reason from order_stop_requests where order_id=?) stop,
                   exists(select from order_stop_requests where order_id=? and coordinated_at is not null) coordinated,
                   (select reason from order_workflow_closures where order_id=?) reason
            """,s.orderId(),s.orderId(),s.orderId());
        return new Page(c.scope,s.workflowVersion(),finished,flags.allows(action)&&view(s,c.actor).availableActions().contains(action),
            c.booking!=null,c.booking!=null&&(c.booking.departed()!=null||c.booking.started()!=null),
            (String)row.get("stop"),Boolean.TRUE.equals(row.get("coordinated")),(String)row.get("reason"),
            finished&&customer&&row.get("reason")!=null?db.queryForList("""
                select object_id id,item->>'name' label from order_monitoring_object_versions where revision_id=? order by sort_index
                """,c.scope):List.of());
    }
    @GetMapping
    @Transactional
    public ApiResponse<Page> page(@PathVariable String id){return ApiResponse.ok(summary(context(id)));}
    @PostMapping
    @Transactional
    public ApiResponse<Page> close(@PathVariable String id,@Valid @RequestBody End in){
        var c=context(id);
        var s=c.state;
        var status=summary(c);
        check(in.confirmed);
        if(!in.scope.equals(c.scope)||in.version!=s.workflowVersion()||status.finished)throw stale();
        boolean customer=c.actor.role()==RoleCode.CUSTOMER;
        if(customer)check(in.internal.isEmpty());
        if(!customer&&status.stop!=null){
            check(!status.coordinated);
            if(status.departed)SurveyVisits.finish(db,c.booking,c.actor.id(),"CANCEL",in.reason,OffsetDateTime.now());
            db.update("update order_stop_requests set coordinated_at=clock_timestamp(),coordinated_by=?,coordination=? where order_id=?",
                c.actor.id(),in.reason,id);
            return page(id);
        }
        permit(status.allowed);
        if(status.departed){
            check(customer&&status.stop==null);
            db.update("insert into order_stop_requests(order_id,customer_id,reason) values(?,?,?)",id,c.actor.id(),in.reason);
            return page(id);
        }
        check(status.stop==null||status.coordinated);
        if(c.survey!=null){
            for(var slot:db.queryForList("select id from order_survey_appointments where case_id=? and status='OPEN' for update",UUID.class,c.survey))
                SurveyVisits.closeOffer(db,slot,c.actor.id(),"CANCEL",in.reason);
            if(c.booking!=null)SurveyVisits.finish(db,c.booking,c.actor.id(),"CANCEL",in.reason,OffsetDateTime.now());
        }
        var action=customer?Action.CANCEL:Action.REJECT;
        flow.advance(in.operation,new Command(id,s.orderVersion(),s.workflowVersion(),action,s.requestId(),null,null,in.reason),
            null,(locked,cmd)->{});
        db.update("insert into order_workflow_closures(order_id,scope_id,actor_id,action,reason,internal_note) values(?,?,?,?,?,?)",
            id,c.scope,c.actor.id(),action.name(),in.reason,in.internal);
        db.update("update order_scope_offer_states set state='WITHDRAWN',reason=?,version=version+1,closed_at=clock_timestamp() where order_id=? and state='OPEN'",in.reason,id);
        db.update("update order_supplement_fields set state='WITHDRAWN',version=version+1,draft=null where order_id=? and state='OPEN'",id);
        return page(id);
    }
    @PostMapping("/copy")
    @Transactional
    public ApiResponse<UUID> copy(@PathVariable String id,@Valid @RequestBody Copy in){
        var c=context(id);
        permit(c.actor.role()==RoleCode.CUSTOMER);
        check(c.scope.equals(in.scope)&&c.state.stage()==Stage.FINISHED&&summary(c).reason!=null);
        var original=JSON.readValue(db.queryForObject("select body from order_scope_revisions where id=?",String.class,c.scope),OrderDraft.Body.class);
        var selected=original.objects().stream().filter(o->in.objects.contains(o.id())).map(o->
            new OrderDraft.Item(UUID.randomUUID(),o.typeCode(),o.name(),o.description(),o.shape(),o.geometry(),o.answers())).toList();
        check(selected.size()==in.objects.size());
        var body=new OrderDraft.Body(OrderDraft.Step.OBJECTS,
            db.queryForObject("select version from monitoring_object_settings where singleton",Long.class),
            original.area(),selected,Map.of(),2,db.queryForObject("select version from order_service_settings where singleton",Long.class),
            List.of(),List.of(),List.of());
        var draft=drafts.save(new OrderDraft.Save(UUID.randomUUID(),0L,body));
        db.update("insert into order_reorder_sources(new_draft,original_order,actor_id,selected) values(?,?,?,array(select jsonb_array_elements_text(?::jsonb)::uuid))",
            draft.id(),id,c.actor.id(),JSON.writeValueAsString(in.objects));
        return ApiResponse.ok(draft.id());
    }
}
