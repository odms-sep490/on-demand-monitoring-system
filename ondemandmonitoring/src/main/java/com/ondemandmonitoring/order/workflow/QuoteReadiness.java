package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.ChecklistReadiness;
import com.ondemandmonitoring.order.draft.ManagerChecklistReview;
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
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-readiness/{id}")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.live-readiness-enabled"},havingValue="true")
@PreAuthorize("hasRole('MANAGER')")
@RequiredArgsConstructor
@Transactional(isolation=Isolation.REPEATABLE_READ)
public class QuoteReadiness {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService flow;
    private final WorkflowFeatures flags;
    private final Optional<ManagerChecklistReview> reviews;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public record Result(Set<String> blocked,int work,long images,long videos,long seconds,String token,UUID receipt,
                         long orderVersion,long workflowVersion){}
    public record Reopen(@NotNull UUID operation,long orderVersion,long workflowVersion,
                         @NotNull Stage stage,@NotBlank @Size(max=500) String reason){}
    public record Confirm(@NotNull UUID operation,@NotBlank String token,@AssertTrue boolean confirmed){}
    private record Evaluation(Result result,UUID scope,JsonNode payload){}
    private static ApiException stale(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}

    private State access(String id) {
        if(!flow.readable()||!flags.allows(Action.COMPLETE_REVIEW)||reviews.isEmpty())
            throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var s=flow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var u=users.getCurrentUser();
        if(u.getRole().getCode()!=RoleCode.MANAGER||!u.getId().equals(s.manager())||
            !Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from users u join roles r on r.role_id=u.role_id
                where u.id=? and u.is_active and r.is_active and r.code='MANAGER')
                """,Boolean.class,u.getId())))throw new ApiException(ErrorCode.ACCESS_DENIED);
        return s;
    }

    private Evaluation evaluate(State s) {
        var row=db.queryForObject("select to_jsonb(q) from odms_quote_inputs q where order_id=?",
            (r,i)->JSON.readTree(r.getString(1)),s.orderId());
        var scope=UUID.fromString(row.path("scope_id").asText());
        var review=reviews.orElseThrow().get(s.orderId(),scope).getData();
        var facts=new TreeMap<String,JsonNode>();
        db.query("select target_key,facts from odms_quote_item_inputs where scope_id=? order by target_key",
            r->{facts.put(r.getString(1),JSON.readTree(r.getString(2)));},scope);
        var evidence=ChecklistReadiness.inspect(review,facts);
        var blocked=new TreeSet<String>();
        evidence.blocked().forEach(x->blocked.add(x.name()));
        Map.ofEntries(Map.entry("CUSTOMER_INFORMATION","contact"),Map.entry("AREA","area_ok"),
            Map.entry("OBJECT","objects_ok"),Map.entry("SERVICE","services_ok"),Map.entry("SCHEDULE","scheduled"),
            Map.entry("VERSION","versions_ok"),Map.entry("INTEGRITY","integrity_ok"),Map.entry("SURVEY","surveyed"),
            Map.entry("FEASIBILITY","feasible"),Map.entry("AUTHORIZATION","authorized"),Map.entry("SUPPLEMENT","supplements_ok"),
            Map.entry("CONSENT","consent"),Map.entry("OPEN_ACTIONS","actions_ok"))
            .forEach((code,field)->{if(!row.path(field).asBoolean(false))blocked.add(code);});
        boolean locked=s.stage()==Stage.READY_FOR_QUOTATION;
        if(!locked&&s.stage()!=Stage.SCOPE_CONFIRMATION)blocked.add("ORDER_STATE");
        if(review.version()!=row.path("review_version").asLong(-1))blocked.add("VERSION");
        // A separate request cannot disappear from the scope when no canonical work was allocated.
        if(review.targets().stream().anyMatch(t->!t.key().startsWith("ITEM:")))blocked.add("PRICING_INPUT");
        if(row.path("snapshot").path("preview").path("blocking").asBoolean(false))blocked.add("INTEGRITY");
        if(!facts.keySet().equals(review.targets().stream().map(ManagerChecklistReview.Target::key)
                .filter(k->k.startsWith("ITEM:")).collect(java.util.stream.Collectors.toSet())))blocked.add("INTEGRITY");
        var volume=QuoteWorkload.measure(evidence.work());
        blocked.addAll(volume.blocked());
        long images=volume.images(),videos=volume.videos(),seconds=volume.seconds();
        if(images+videos==0)blocked.add("DELIVERABLE");
        if(row.path("square_meters").asDouble()<=0||!blocked.isEmpty())blocked.add("PRICING_INPUT");
        var payload=JSON.createObjectNode().put("schemaVersion",1).put("reviewVersion",review.version())
            .put("images",images).put("videos",videos).put("seconds",seconds);
        payload.set("scope",row);
        payload.set("work",JSON.valueToTree(evidence.work()));
        payload.set("allocations",JSON.valueToTree(volume.allocations()));
        var token=ScopeRepository.digest(List.of(s.orderId(),s.manager(),s.orderVersion()-(locked?1:0),
            s.workflowVersion()-(locked?1:0),payload));
        UUID receipt=null;
        if(locked){
            receipt=db.query("""
                select id from order_quote_receipts where order_id=? and workflow_version=? and order_version=?
                and fingerprint=? and actor_id=?
                """,(r,i)->r.getObject(1,UUID.class),s.orderId(),s.workflowVersion(),s.orderVersion(),token,s.manager())
                .stream().findFirst().orElse(null);
            if(receipt==null)blocked.add("VERSION");
        }
        return new Evaluation(new Result(blocked,evidence.work().size(),images,videos,seconds,
            blocked.isEmpty()&&!locked?token:null,receipt,s.orderVersion(),s.workflowVersion()),scope,payload);
    }

    @GetMapping
    public ApiResponse<Result> preview(@PathVariable String id){return ApiResponse.ok(evaluate(access(id)).result);}

    @PostMapping
    public ApiResponse<Result> complete(@PathVariable String id,@Valid @RequestBody Confirm request){
        var s=access(id);
        var e=evaluate(s);
        if(!request.confirmed||!e.result.blocked.isEmpty())throw stale();
        if(request.operation.equals(e.result.receipt)&&Boolean.TRUE.equals(db.queryForObject(
            "select fingerprint=? from order_quote_receipts where id=?",Boolean.class,request.token,request.operation)))
            return ApiResponse.ok(e.result);
        if(!request.token.equals(e.result.token)||request.operation==null)throw stale();
        flow.advance(request.operation,new Command(id,s.orderVersion(),s.workflowVersion(),Action.COMPLETE_REVIEW,
            null,null,null,null),null,(locked,command)->{});
        db.update("""
            insert into order_quote_receipts(id,order_id,scope_id,workflow_version,order_version,actor_id,fingerprint,payload)
            values(?,?,?,?,?,?,?,?::jsonb)
            """,request.operation,id,e.scope,s.workflowVersion()+1,s.orderVersion()+1,s.manager(),request.token,JSON.writeValueAsString(e.payload));
        var result=evaluate(access(id)).result;
        if(!request.operation.equals(result.receipt)||!result.blocked.isEmpty())throw stale();
        return ApiResponse.ok(result);
    }

    @PostMapping("/reopen")
    public ApiResponse<View> reopen(@PathVariable String id,@Valid @RequestBody Reopen request){
        access(id);
        return ApiResponse.ok(flow.advance(request.operation,new Command(id,request.orderVersion,request.workflowVersion,
            Action.REASSESS,null,null,request.stage,request.reason),null,(locked,command)->{}));
    }

    // Internal consumer only. Never return the raw snapshot through a public endpoint.
    public JsonNode handoff(String id,UUID receipt){
        var current=evaluate(access(id)).result;
        if(receipt==null||!receipt.equals(current.receipt)||!current.blocked.isEmpty())throw stale();
        return db.queryForObject("select payload || jsonb_build_object('receiptId',id) from order_quote_receipts where id=? and order_id=?",
            (r,i)->JSON.readTree(r.getString(1)),receipt,id);
    }
}
