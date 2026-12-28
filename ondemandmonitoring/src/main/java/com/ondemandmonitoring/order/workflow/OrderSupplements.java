package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.order.files.OrderFiles;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-supplements/{id}")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.supplement-enabled","odms.order-v2.field-request-enabled"},havingValue="true")
@PreAuthorize("hasAnyRole('CUSTOMER','MANAGER')")
@RequiredArgsConstructor
public class OrderSupplements {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService flow;
    private final WorkflowFeatures flags;
    private final Optional<OrderFiles> files;
    public enum Priority {REQUIRED,CONDITIONAL,OPTIONAL}
    public enum ResponseType {CORRECTION,EXPLANATION,DOCUMENT}
    public enum Act {DRAFT,SUBMIT,UNAVAILABLE,ALTERNATIVE,HELP,ADVISE,EXTEND,ACCEPT,REVISE,WITHDRAW}
    public record Message(String action,String note,long version){}
    public record Question(@NotBlank @Size(max=100) String target,@NotBlank @Size(max=1000) String question,
        @NotNull Priority priority,@NotNull ResponseType type){}
    public record Issue(@NotNull UUID scope,long version,@NotNull @Future Instant due,
        @NotNull @Size(max=500) String explanation,@NotEmpty @Size(max=50) List<@NotNull @Valid Question> questions){}
    public record Answer(@NotNull UUID scope,@NotNull UUID field,long version,@NotNull Act action,
        @NotNull @Size(max=2000) String text){}
    public record Target(String key,String label,String original){}
    public record Item(UUID id,UUID round,int number,Instant due,String target,String label,String original,String question,
        String priority,String type,String state,long version,String draft,String reply,String kind,String review,String assistance,
        List<Message> discussion){}
    public record Page(UUID scope,long version,boolean canIssue,List<Target> targets,List<Item> fields){}
    private record Context(State state,Actor actor,UUID scope,boolean manager){}
    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void check(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void permit(boolean ok){if(!ok)throw new ApiException(ErrorCode.ACCESS_DENIED);}
    private Context context(String id){
        if(!flow.readable()||!flags.allows(Action.WITHDRAW_INFO))throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var user=users.getCurrentUser();
        var a=new Actor(user.getId(),user.getRole().getCode());
        var s=flow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        boolean manager=a.role()==RoleCode.MANAGER;
        permit(manager?a.id().equals(s.manager()):a.role()==RoleCode.CUSTOMER&&a.id().equals(s.customer()));
        permit(!db.queryForList("select u.id from users u join roles r on r.role_id=u.role_id where u.id=? and r.code=? and u.is_active and r.is_active for share of u,r",
            a.id(),a.role().name()).isEmpty());
        return new Context(s,a,db.queryForObject("select current_id from order_scope_heads where order_id=? for share",UUID.class,id),manager);
    }
    private List<Target> targets(Context c){
        return db.query("""
            select 'address','Địa chỉ',coalesce(o.address,'') from orders o where id=?
            union all select 'description/'||object_id,item->>'name',coalesce(item->>'description','')
              from order_monitoring_object_versions where revision_id=?
            union all select 'purpose/'||a.application_id,concat(v.item->>'name',' · ',left(a.application_id::text,8)),coalesce(a.application->>'purpose','')
              from order_object_services a join order_monitoring_object_versions v on a.revision_id=v.revision_id and a.object_id=v.object_id
              where a.revision_id=?
            union all select 'task/'||object_id||'/'||item_key,content,content from order_checklist_items
              where scope_revision_id=? and item_key is not null order by 1
            """,(r,i)->new Target(r.getString(1),r.getString(2),r.getString(3)),c.state.orderId(),c.scope,c.scope,c.scope);
    }
    private List<Item> items(Context c){
        var messages=new HashMap<UUID,List<Message>>();
        db.query("""
            select a.field_id,a.action,a.note,a.version from order_supplement_actions a
            join order_supplement_fields f on f.id=a.field_id where f.order_id=? and f.scope_id=?
            and a.action in ('HELP','ADVISE','EXTEND') order by a.field_id,a.version
            """,r->{messages.computeIfAbsent(r.getObject(1,UUID.class),k->new ArrayList<>())
                .add(new Message(r.getString(2),r.getString(3),r.getLong(4)));},c.state.orderId(),c.scope);
        return db.query("""
            select f.id,r.id,r.number,coalesce(d.due_at,r.due_at),f.target,f.label,f.original,f.question,f.priority,f.response_type,
              f.state,f.version,case when ? then null else f.draft end,f.reply,f.response_kind,f.review,
              (select note from order_supplement_actions a where a.field_id=f.id and a.action in ('HELP','EXTEND') order by a.version desc limit 1)
            from order_supplement_fields f join order_supplement_rounds r on r.id=f.round_id
            left join odms_workflow_deadlines d on d.order_id=f.order_id and d.request_id=r.id
            where f.order_id=? and f.scope_id=? order by r.number desc,f.target
            """,(r,i)->new Item(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getInt(3),r.getTimestamp(4).toInstant(),
            r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),r.getString(10),r.getString(11),r.getLong(12),
            r.getString(13),r.getString(14),r.getString(15),r.getString(16),r.getString(17),
            messages.getOrDefault(r.getObject(1,UUID.class),List.of())),c.manager,c.state.orderId(),c.scope);
    }
    private boolean canIssue(Context c){
        return c.manager && Action.REQUEST_INFO.from.contains(c.state.stage());
    }
    @GetMapping
    @Transactional
    public ApiResponse<Page> page(@PathVariable String id){
        var c=context(id);
        return ApiResponse.ok(new Page(c.scope,c.state.workflowVersion(),canIssue(c),canIssue(c)?targets(c):List.of(),items(c)));
    }
    private void move(Context c,Action action,UUID request,Instant due){
        var s=c.state;
        flow.advance(UUID.randomUUID(),new Command(s.orderId(),s.orderVersion(),s.workflowVersion(),action,request,null,null,null),due,(locked,cmd)->{});
    }
    @PostMapping
    @Transactional
    public ApiResponse<Page> issue(@PathVariable String id,@RequestBody @Valid Issue in){
        var c=context(id);
        permit(canIssue(c));
        if(!c.scope.equals(in.scope)||c.state.workflowVersion()!=in.version)throw conflict();
        var allowed=new HashMap<String,Target>();
        for(var t:targets(c))allowed.put(t.key,t);
        var previous=new HashMap<String,Item>();
        int number=1;
        for(var item:items(c)){
            previous.putIfAbsent(item.target,item);
            number=Math.max(number,item.number+1);
        }
        check(number<4||!in.explanation.isBlank());
        var seen=new HashSet<String>();
        for(var q:in.questions){
            check(allowed.containsKey(q.target)&&seen.add(q.target));
            if(q.type==ResponseType.DOCUMENT)check(q.priority==Priority.REQUIRED&&files.isPresent()&&flags.filesEnabled("SUPPLEMENT"));
            var old=previous.get(q.target);
            if(old!=null){
                if(Set.of("OPEN","SENT").contains(old.state))throw conflict();
                check(!old.state.equals("ACCEPTED")||!in.explanation.isBlank());
                check(!old.state.equals("REVISION")||q.priority!=Priority.OPTIONAL);
            }
        }
        var round=UUID.randomUUID();
        db.update("insert into order_supplement_rounds(id,order_id,scope_id,number,manager_id,due_at,explanation) values(?,?,?,?,?,?,?)",
            round,id,c.scope,number,c.actor.id(),java.sql.Timestamp.from(in.due),in.explanation);
        for(var q:in.questions){
            var old=previous.get(q.target);
            var t=allowed.get(q.target);
            var fieldId=UUID.randomUUID();
            db.update("""
                insert into order_supplement_fields(id,round_id,order_id,scope_id,target,label,original,question,priority,response_type,stage_gate,previous_id)
                values(?,?,?,?,?,?,?,?,?,?,?,?)
                """,fieldId,round,id,c.scope,q.target,t.label,t.original,q.question,q.priority.name(),q.type.name(),
                switch(q.priority){case REQUIRED->"REVIEW";case CONDITIONAL->"QUOTE";case OPTIONAL->"NONE";},old==null?null:old.id);
            if(q.type==ResponseType.DOCUMENT)
                files.orElseThrow().provision(fieldId,"SUPPLEMENT",null,id,c.scope,fieldId,Map.of(fieldId,true));
        }
        if(in.questions.stream().anyMatch(q->q.priority==Priority.REQUIRED))move(c,Action.REQUEST_INFO,round,in.due);
        return page(id);
    }
    @PostMapping("/action")
    @Transactional
    public ApiResponse<Page> action(@PathVariable String id,@Valid @RequestBody Answer in){
        var c=context(id);
        if(!in.scope.equals(c.scope)||Set.of(Stage.FINISHED,Stage.READY_FOR_QUOTATION).contains(c.state.stage()))throw conflict();
        var all=items(c);
        var f=all.stream().filter(x->x.id.equals(in.field)).findFirst().orElseThrow(OrderSupplements::conflict);
        if(f.version!=in.version)throw conflict();
        boolean review=in.action==Act.ACCEPT||in.action==Act.REVISE;
        boolean withdraw=in.action==Act.WITHDRAW;
        boolean advice=in.action==Act.ADVISE;
        permit(c.manager==(review||withdraw||advice));
        if(advice)check(!f.discussion.isEmpty()&&!f.discussion.getLast().action.equals("ADVISE"));
        if(advice||in.action==Act.HELP||in.action==Act.EXTEND)check(f.discussion.size()<100);
        check(in.action==Act.DRAFT||!in.text.isBlank());
        if(review?!f.state.equals("SENT"):!f.state.equals("OPEN"))throw conflict();
        boolean draft=in.action==Act.DRAFT;
        boolean submit=!c.manager&&!draft&&in.action!=Act.HELP&&in.action!=Act.EXTEND;
        if(f.type.equals("DOCUMENT")&&in.action==Act.SUBMIT)files.orElseThrow(OrderSupplements::conflict).seal(f.id);
        String next=switch(in.action){
            case WITHDRAW->"WITHDRAWN";case ACCEPT->"ACCEPTED";case REVISE->"REVISION";
            case SUBMIT,UNAVAILABLE,ALTERNATIVE->"SENT";default->"OPEN";
        };
        if(db.update("""
            update order_supplement_fields set version=version+1,state=?,
            draft=case when ? then ? when ? then null else draft end,
            reply=case when ? then ? else reply end,response_kind=case when ? then ? else response_kind end,
            answered_at=case when ? then clock_timestamp() else answered_at end,
            review=case when ? then ? else review end where id=? and version=?
            """,next,draft,in.text,submit||withdraw,submit,in.text,submit,in.action.name(),submit,review||withdraw,in.text,f.id,in.version)!=1)throw conflict();
        if(!draft)db.update("insert into order_supplement_actions(field_id,version,actor_id,action,note) values(?,?,?,?,?)",
            f.id,in.version+1,c.actor.id(),in.action.name(),in.text);
        if((withdraw||submit)&&f.round.equals(c.state.requestId())&&all.stream().noneMatch(other->
             other.round.equals(f.round)&&!other.id.equals(f.id)&&other.priority.equals("REQUIRED")&&other.state.equals("OPEN")))
            move(c,withdraw?Action.WITHDRAW_INFO:Action.RESPOND,f.round,null);
        return page(id);
    }
}
