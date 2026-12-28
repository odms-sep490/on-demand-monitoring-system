package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.ScopeRepository;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.workflow.SurveyPlanning.Choice;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-intake/{id}/feasibility")
@PreAuthorize("hasRole('MANAGER')")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.assignment-enabled","odms.order-v2.review-enabled"},havingValue="true")
@RequiredArgsConstructor
public class OrderFeasibility {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService workflow;
    private final WorkflowFeatures features;
    private final MonitoringAreaService areas;
    private final TransactionTemplate tx;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final ZoneId LOCAL=ZoneId.of("Asia/Ho_Chi_Minh");

    public record Target(@NotNull UUID objectId,boolean accessible,boolean feasible,
                         @NotBlank @Size(max=120) String responsible,@NotBlank @Size(max=500) String conditions,
                         @NotBlank @Size(max=200) String costImpact) {}
    public record Input(@NotNull UUID operation,@NotNull UUID scope,long version,long workflowVersion,
                        @NotNull LocalDate validUntil,@NotBlank @Size(max=500) String evidence,
                        @NotEmpty List<@NotNull @Valid Target> targets,boolean requestSurvey,
                        Long policyVersion,List<@NotNull @Valid Choice> choices) {
        public Input(UUID op,UUID scope,long version,long workflowVersion,LocalDate until,String evidence,List<Target> targets,boolean request){
            this(op,scope,version,workflowVersion,until,evidence,targets,request,null,null);
        }
    }
    public record Preview(String area,List<Map<String,Object>> targets,List<Map<String,Object>> services,MonitoringAreaService.Result assessment,
                          boolean surveyEnabled,String evidence,LocalDate validUntil,SurveyPlanning.Policy policy,List<Map<String,Object>> candidates) {}

    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void require(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private Actor owner(String id,UUID scope,boolean lock){
        var u=users.getCurrentUser();
        if(!workflow.readable() || !features.allows(Action.CLAIM))throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var s=workflow.load(id,lock).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        if(u.getRole().getCode()!=RoleCode.MANAGER || !u.getId().equals(s.manager()) ||
                db.queryForList("""
                    select u.id from users u join roles r on r.role_id=u.role_id
                    where u.is_active and r.is_active and r.code='MANAGER' and u.id=?
                    """+(lock?" for share of u,r":""),u.getId()).isEmpty())throw new ApiException(ErrorCode.ACCESS_DENIED);
        if(db.queryForList("select order_id from order_scope_heads where order_id=? and current_id=?"+(lock?" for share":""),id,scope).isEmpty())
            throw conflict();
        return new Actor(u.getId(),RoleCode.MANAGER);
    }

    private String geometry(UUID scope){
        return db.queryForObject("select ST_AsGeoJSON(area,15) from order_scope_revisions where id=?",String.class,scope);
    }

    @GetMapping
    public ApiResponse<Preview> preview(@PathVariable String id,@RequestParam UUID scope){
        owner(id,scope,false);
        require(workflow.load(id,false).orElseThrow().stage()==Stage.FEASIBILITY_REVIEW);
        var area=geometry(scope);
        var result=areas.preview(JSON.readValue(area,Map.class));
        return tx.execute(status->{
            owner(id,scope,true);
            require(workflow.load(id,false).orElseThrow().stage()==Stage.FEASIBILITY_REVIEW);
            var targets=db.queryForList("""
                with latest as (select * from order_feasibility_reviews where scope_id=? order by checked_at desc limit 1)
                select v.object_id,v.item->>'name' label,ST_AsGeoJSON(v.boundary) boundary,
                   t.accessible,t.feasible,t.responsible,t.conditions,t.cost_impact,l.evidence,l.valid_until
                from order_monitoring_object_versions v left join latest l on l.scope_id=v.revision_id
                left join order_feasibility_targets t on t.review_id=l.id and t.object_id=v.object_id
                where v.revision_id=? order by v.sort_index
                """,scope,scope);
            require(!targets.isEmpty());
            var first=targets.getFirst();
            var policy=SurveyPlanning.policy(db);
            return ApiResponse.ok(new Preview(area,targets,services(scope),result,features.allows(Action.REQUIRE_SURVEY),
                    (String)first.get("evidence"),first.get("valid_until") instanceof java.sql.Date d?d.toLocalDate():null,policy,SurveyPlanning.candidates(db,scope,policy)));
        });
    }

    private List<Map<String,Object>> services(UUID scope){
        return db.queryForList("""
            select a.object_id,a.application_id,v.item->>'name' label,
                r.service_snapshot->'applications'->(a.application_id::text)->'service'->>'nameVi' name_vi,
                r.service_snapshot->'applications'->(a.application_id::text)->'service'->>'nameEn' name_en,
                a.source_type
            from order_object_services a join order_scope_revisions r on r.id=a.revision_id
            join order_monitoring_object_versions v on v.revision_id=r.id and v.object_id=a.object_id
            where r.id=? order by v.sort_index,a.application_id
            """,scope);
    }

    @GetMapping("/survey")
    public ApiResponse<List<Map<String,Object>>> survey(@PathVariable String id,@RequestParam UUID scope){
        return tx.execute(status->{
            owner(id,scope,true);
            require(features.allows(Action.REQUIRE_SURVEY) && workflow.load(id,false).orElseThrow().stage()==Stage.SURVEY);
            var decisions=db.queryForList("""
                select t.application_id,t.decision,t.reason,least(f.valid_until,t.effective_until) valid_until,t.report_id from order_survey_targets t
                join order_feasibility_reviews f on f.id=t.case_id where t.case_id=(
                  select id from order_survey_cases where scope_id=? order by created_at desc limit 1)
                """,scope);
            var rows=services(scope);
            var lookup=new HashMap<Object,Map<String,Object>>();
            for(var d:decisions)lookup.put(d.get("application_id"),d);
            require(!rows.isEmpty() && rows.size()==lookup.size());
            for(var row:rows)row.putAll(lookup.get(row.get("application_id")));
            return ApiResponse.ok(rows);
        });
    }

    private boolean replay(String id,Actor actor,Input input){
        var rows=db.queryForList("select fingerprint from order_intake_commands where order_id=? and actor_id=? and operation_id=?",
                String.class,id,actor.id(),input.operation);
        if(rows.isEmpty())return false;
        if(!rows.getFirst().equals(ScopeRepository.digest(input)))throw conflict();
        return true;
    }

    @PostMapping
    public ApiResponse<Boolean> assess(@PathVariable String id,@Valid @RequestBody Input input){
        var actor=owner(id,input.scope,false);
        if(replay(id,actor,input))return ApiResponse.ok(true);
        require(workflow.load(id,false).orElseThrow().stage()==Stage.FEASIBILITY_REVIEW);
        var polygon=MonitoringAreaService.parse(JSON.readValue(geometry(input.scope),Map.class));
        // Do not hold the order lock while waiting for an external service.
        var result=areas.check(polygon);
        var time=OffsetDateTime.now(LOCAL);
        tx.executeWithoutResult(status->{
            var a=owner(id,input.scope,true);
            if(replay(id,a,input))return;
            var s=workflow.load(id,false).orElseThrow();
            if(s.stage()!=Stage.FEASIBILITY_REVIEW || s.orderVersion()!=input.version || s.workflowVersion()!=input.workflowVersion)
                throw conflict();
            require(!input.validUntil.isBefore(LocalDate.now(LOCAL)));
            var objects=db.queryForList("select object_id from order_monitoring_object_versions where revision_id=?",UUID.class,input.scope);
            require(!objects.isEmpty() && objects.size()==input.targets.size() &&
                    new HashSet<>(objects).equals(new HashSet<>(input.targets.stream().map(Target::objectId).toList())));
            if(input.requestSurvey){
                require(features.allows(Action.REQUIRE_SURVEY) && "VALID".equals(result.status()) &&
                        result.errors().isEmpty() && result.warnings().isEmpty() && result.equals(areas.checkRegion(polygon))
                        && input.targets.stream().allMatch(t->t.accessible && t.feasible));
            }
            db.update("insert into order_intake_commands(order_id,actor_id,operation_id,fingerprint) values(?,?,?,?)",
                    id,a.id(),input.operation,ScopeRepository.digest(input));
            db.update("""
                insert into order_feasibility_reviews(id,order_id,scope_id,actor_id,checked_at,source,assessment,evidence,valid_until,outcome)
                values(?,?,?,?,?,?,?::jsonb,?,?,?)
                """,input.operation,id,input.scope,a.id(),time,
                    result.errors().isEmpty()?"ADMIN + https://cambay.mod.gov.vn/":"ADMIN",
                    JSON.writeValueAsString(result),input.evidence,input.validUntil,
                    input.requestSurvey?"SURVEY":"BLOCKED");
            for(var t:input.targets)db.update("""
                insert into order_feasibility_targets(review_id,scope_id,object_id,accessible,feasible,responsible,conditions,cost_impact)
                values(?,?,?,?,?,?,?,?)
                """,input.operation,input.scope,t.objectId,t.accessible,t.feasible,t.responsible,t.conditions,t.costImpact);
            if(input.requestSurvey){
                var action=SurveyPlanning.plan(db,input);
                workflow.advance(input.operation,new Command(id,input.version,input.workflowVersion,action,
                        null,null,null,null),null,(state,c)->{});
            }else{
                db.update("update orders set version=version+1,updated_at=now() where id=?",id);
                db.update("update order_workflows set workflow_version=workflow_version+1 where order_id=?",id);
                WorkflowHistory.recordEvent(db,s,workflow.load(id,false).orElseThrow(),a,input.operation,WorkflowCorrelationFilter.current(),
                        "FEASIBILITY_BLOCKED",false,null,input.evidence,false);
            }
        });
        return ApiResponse.ok(true);
    }
}
