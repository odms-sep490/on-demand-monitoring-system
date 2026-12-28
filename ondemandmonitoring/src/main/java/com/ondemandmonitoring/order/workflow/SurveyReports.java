package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.files.OrderFiles;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-surveys/{id}/report")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.report-enabled","odms.order-v2.files-enabled"},havingValue="true")
@PreAuthorize("hasRole('MANAGER')")
@RequiredArgsConstructor
public class SurveyReports {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService workflow;
    private final WorkflowFeatures features;
    private final OrderFiles files;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final ZoneId LOCAL=ZoneId.of("Asia/Ho_Chi_Minh");
    public enum Verdict { FEASIBLE, CONDITIONAL, ADJUSTMENT_REQUIRED, NOT_FEASIBLE, UNVERIFIED, NOT_APPLICABLE }
    public enum Source { OBSERVED, MEASURED, ESTIMATED }
    public record Finding(@NotNull UUID key,UUID objectId,UUID applicationId,UUID itemKey,
            @NotNull Source source,@NotNull Verdict result,@Size(max=1200) String observation,
            @Size(max=1200) String recommendation,@Size(max=120) String measurement,
            @DecimalMin("-90") @DecimalMax("90") Double latitude,@DecimalMin("-180") @DecimalMax("180") Double longitude,
            boolean shared,boolean needsAction,@NotNull @Size(max=30) List<@NotNull UUID> attachments){}
    public record Body(@Size(max=1000) String attendees,@Size(max=3000) String internal,
            @Size(max=2000) String summary,@NotNull Verdict conclusion,
            @NotNull @Size(max=200) List<@Valid @NotNull Finding> findings){}
    public record Save(@NotNull UUID document,long version,@NotNull @Valid Body body){}
    public record Seal(@NotNull UUID document,long version,long workflowVersion,@NotNull LocalDate validUntil,
            boolean publish,@Size(max=500) String reason){}
    public record Document(UUID id,long version,Body body,UUID previous){}
    public record Report(UUID id,int revision,LocalDate surveyedOn,LocalDate validUntil,Body body,boolean published,String reason){}
    public record Page(UUID caseId,long workflowVersion,boolean editable,boolean ready,Document draft,List<Report> history,
                       List<Map<String,Object>> targets,List<Map<String,Object>> tasks,List<Map<String,Object>> assets,List<UUID> resolved){}
    private record Context(State state,Actor actor,UUID key,UUID scope){}
    private static void require(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static boolean filled(String s){return s!=null&&!s.isBlank();}
    private Context context(String id,boolean lock){
        if(!features.filesEnabled("SURVEY")||!workflow.readable())throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var u=users.getCurrentUser();
        var a=new Actor(u.getId(),u.getRole().getCode());
        var s=workflow.load(id,lock).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        if(!(a.role()==RoleCode.MANAGER && a.id().equals(s.manager()) || !lock && a.role()==RoleCode.CUSTOMER && a.id().equals(s.customer())))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        if(db.queryForList("select u.id from users u join roles r on r.role_id=u.role_id where u.is_active and r.is_active and u.id=? and r.code=?",
                a.id(),a.role().name()).isEmpty())throw new ApiException(ErrorCode.ACCESS_DENIED);
        return db.query("""
            select c.id,h.current_id from order_scope_heads h join order_survey_cases c on c.scope_id=h.current_id
            where h.order_id=? order by c.created_at desc limit 1
            """+(lock?" for share of h":""),(r,i)->new Context(s,a,r.getObject(1,UUID.class),r.getObject(2,UUID.class)),id)
            .stream().findFirst().orElse(new Context(s,a,null,null));
    }
    private boolean editable(Context c){
        return c.key!=null && (c.state.stage()==Stage.SURVEY || c.state.stage()==Stage.SCOPE_PREPARATION &&
            !db.queryForList("select id from order_survey_report_documents where case_id=? and revision_id is not null",c.key).isEmpty());
    }
    private Document draft(Context c){
        return db.query("select id,version,body,previous_id from order_survey_report_documents where case_id=? and revision_id is null",
            (r,i)->new Document(r.getObject(1,UUID.class),r.getLong(2),JSON.readValue(r.getString(3),Body.class),
                r.getObject(4,UUID.class)),c.key).stream().findFirst().orElse(null);
    }
    private static Body visible(Body body){
        return new Body(null,null,body.summary,body.conclusion,body.findings.stream().filter(Finding::shared).toList());
    }
    private List<Report> reports(Context c,boolean customer){
        return db.query("""
            select d.id,r.revision,r.surveyed_on,r.valid_until,d.body,d.published,d.correction_reason
            from order_survey_report_documents d join order_survey_report_revisions r on r.id=d.revision_id
            where d.case_id=? and (not ? or (d.published and r.revoked_at is null)) order by r.revision desc
            """,(r,i)->{
                var body=JSON.readValue(r.getString(5),Body.class);
                return new Report(r.getObject(1,UUID.class),r.getInt(2),r.getObject(3,LocalDate.class),r.getObject(4,LocalDate.class),
                    customer?visible(body):body,r.getBoolean(6),customer?null:r.getString(7));
            },c.key,customer);
    }
    private List<Map<String,Object>> tasks(Context c){
        return db.queryForList("""
            select s.application_id,s.item_key,s.code from order_checklist_item_sources s
            join order_survey_targets t on t.application_id=s.application_id and t.scope_id=s.scope_id
            where t.case_id=? and s.item_key is not null order by s.code
            """,c.key);
    }
    @GetMapping
    @Transactional(readOnly=true)
    public ApiResponse<Page> page(@PathVariable String id){
        var c=context(id,false);
        if(c.key==null)return ApiResponse.ok(null);
        var history=reports(c,false);
        return ApiResponse.ok(new Page(c.key,c.state.workflowVersion(),editable(c),
            db.queryForObject("select odms_report_ready(?)",Boolean.class,c.key),draft(c),history,
            SurveyVisits.targets(db,c.key),tasks(c),db.queryForList("""
                select f.id,f.round_id,f.filename from order_files f join order_survey_report_documents d on d.id=f.round_id
                where d.case_id=? and f.state='READY' and d.revision_id is not null
                """,c.key),history.isEmpty()?List.of():db.queryForList("select finding_id from order_survey_finding_resolutions where report_id=?",
                        UUID.class,history.getFirst().id)));
    }
    @GetMapping("/published")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional(readOnly=true)
    public ApiResponse<List<Report>> published(@PathVariable String id){
        return ApiResponse.ok(reports(context(id,false),true));
    }
    @GetMapping("/published/{report}/{file}")
    @PreAuthorize("hasRole('CUSTOMER')")
    public org.springframework.http.ResponseEntity<byte[]> attachment(@PathVariable String id,@PathVariable UUID report,
            @PathVariable UUID file) throws java.io.IOException {
        var download=files.publishedSurvey(id,report,file);
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control","private, no-store")
            .header("Content-Disposition","attachment").header("Content-Type",download.metadata().mime()).body(download.bytes());
    }
    @PostMapping("/draft")
    @Transactional
    public ApiResponse<Document> open(@PathVariable String id,@RequestParam UUID caseId){
        var c=context(id,true);
        if(!editable(c)||!caseId.equals(c.key))throw conflict();
        var draft=draft(c);
        if(draft!=null)return ApiResponse.ok(draft);
        var history=reports(c,false);
        var previous=history.isEmpty()?null:history.getFirst();
        var body=previous==null?new Body("","","",Verdict.UNVERIFIED,List.of()):previous.body;
        var key=UUID.randomUUID();
        files.provision(key,"SURVEY",null,id,c.scope,null,Map.of(key,false));
        db.update("""
            insert into order_survey_report_documents(id,case_id,previous_id,actor_id,body) values(?,?,?,?,?::jsonb)
            """,key,c.key,previous==null?null:previous.id,c.actor.id(),JSON.writeValueAsString(body));
        return ApiResponse.ok(draft(c));
    }
    private void validate(Context c,Body body,boolean closing){
        var targets=SurveyVisits.targets(db,c.key);
        var tasks=tasks(c);
        var keys=new HashSet<UUID>();
        var assets=new HashSet<>(db.queryForList("""
            select f.id from order_files f join order_survey_report_documents d on d.id=f.round_id
            join order_file_links l on l.file_id=f.id and l.round_id=d.id and l.item_id=d.id
            where d.case_id=? and f.state='READY'
            """,UUID.class,c.key));
        for(var f:body.findings){
            require(keys.add(f.key) && assets.containsAll(f.attachments) && new HashSet<>(f.attachments).size()==f.attachments.size());
            require((f.latitude==null)==(f.longitude==null));
            if(f.objectId!=null)require(targets.stream().anyMatch(t->f.objectId.equals(t.get("object_id")) &&
                    (f.applicationId==null || f.applicationId.equals(t.get("application_id")))));
            else require(f.applicationId==null);
            if(f.itemKey!=null)require(f.applicationId!=null && tasks.stream().anyMatch(t->f.applicationId.equals(t.get("application_id"))
                    && f.itemKey.equals(t.get("item_key"))));
            if(closing)require(filled(f.observation) && (f.source==Source.OBSERVED||filled(f.measurement)));
        }
        if(closing)require(filled(body.attendees)&&filled(body.summary)&&!targets.isEmpty());
    }
    @PutMapping("/draft")
    @Transactional
    public ApiResponse<Document> save(@PathVariable String id,@Valid @RequestBody Save in){
        var c=context(id,true);
        if(!editable(c))throw conflict();
        validate(c,in.body,false);
        if(db.update("""
            update order_survey_report_documents set body=?::jsonb,version=version+1,updated_at=clock_timestamp(),actor_id=?
            where id=? and case_id=? and revision_id is null and version=?
            """,JSON.writeValueAsString(in.body),c.actor.id(),in.document,c.key,in.version)!=1)throw conflict();
        return ApiResponse.ok(draft(c));
    }
    private static boolean blocks(Verdict v){return v!=Verdict.FEASIBLE && v!=Verdict.CONDITIONAL;}
    @PostMapping("/seal")
    @Transactional
    public ApiResponse<Boolean> seal(@PathVariable String id,@Valid @RequestBody Seal in){
        var c=context(id,true);
        var history=reports(c,false);
        if(!history.isEmpty()&&history.getFirst().id.equals(in.document))return ApiResponse.ok(true);
        var doc=draft(c);
        if(!editable(c)||doc==null||!doc.id.equals(in.document)||doc.version!=in.version||c.state.workflowVersion()!=in.workflowVersion)throw conflict();
        var body=doc.body;
        validate(c,body,true);
        var now=OffsetDateTime.now(LOCAL);
        var booking=SurveyVisits.booking(db,c.key);
        LocalDate day;
        if(doc.previous==null){
            require(booking!=null && booking.started()!=null && c.state.stage()==Stage.SURVEY);
            day=booking.started().atZoneSameInstant(LOCAL).toLocalDate();
        }else{
            require(filled(in.reason)&&!history.isEmpty()&&doc.previous.equals(history.getFirst().id));
            day=history.getFirst().surveyedOn;
            require(!in.validUntil.isAfter(history.getFirst().validUntil));
        }
        require(!in.validUntil.isBefore(day));
        boolean blocked=blocks(body.conclusion)||body.findings.stream().anyMatch(f->blocks(f.result))
            || body.conclusion==Verdict.CONDITIONAL && body.findings.stream().noneMatch(f->f.needsAction||f.result==Verdict.CONDITIONAL);
        files.seal(doc.id);
        db.update("""
            insert into order_survey_report_revisions(id,case_id,revision,surveyed_on,valid_until,finalized_at)
            select ?,?,coalesce(max(revision),0)+1,?,?,clock_timestamp() from order_survey_report_revisions where case_id=?
            """,doc.id,c.key,day,in.validUntil,c.key);
        db.update("""
            update order_survey_report_documents set revision_id=id,published=?,blocks_scope=?,correction_reason=?,actor_id=? where id=?
            """,in.publish,blocked,in.reason,c.actor.id(),doc.id);
        for(var f:body.findings){
            db.update("insert into order_survey_findings values(?,?,?::jsonb,?,?)",doc.id,f.key,JSON.writeValueAsString(f),f.shared,
                f.needsAction||f.result==Verdict.CONDITIONAL);
            for(var file:f.attachments)db.update("insert into order_survey_finding_files values(?,?,?)",doc.id,f.key,file);
        }
        if(!blocked && body.conclusion==Verdict.FEASIBLE && body.findings.stream().allMatch(f->!f.needsAction && f.result==Verdict.FEASIBLE))
            db.update("""
                insert into order_survey_report_coverage select ?,case_id,application_id from order_survey_targets
                where case_id=? and decision in ('REQUIRED','RECOMMENDED')
                """,doc.id,c.key);
        if(doc.previous==null){
            SurveyVisits.finish(db,booking,c.actor.id(),"REPORTED",null,now);
            workflow.advance(doc.id,new Command(id,c.state.orderVersion(),in.workflowVersion,Action.COMPLETE_SURVEY,null,null,null,null),
                    null,(state,command)->{});
        }else{
            db.update("update orders set version=version+1,updated_at=now() where id=?",id);
            db.update("update order_workflows set workflow_version=workflow_version+1 where order_id=?",id);
            WorkflowHistory.recordEvent(db,c.state,workflow.load(id,false).orElseThrow(),c.actor,doc.id,
                WorkflowCorrelationFilter.current(),"SURVEY_CORRECTED",in.publish,doc.id,in.reason,in.publish);
        }
        return ApiResponse.ok(true);
    }
    public record Resolution(@NotNull UUID report,@NotNull UUID finding,@NotBlank @Size(max=500) String reason){}
    @PostMapping("/resolve")
    @Transactional
    public ApiResponse<Boolean> resolve(@PathVariable String id,@Valid @RequestBody Resolution in){
        var c=context(id,true);
        if(!editable(c)||draft(c)!=null||db.update("""
            insert into order_survey_finding_resolutions(report_id,finding_id,actor_id,reason)
            select f.report_id,f.finding_id,?,? from order_survey_findings f join order_survey_report_documents d on d.id=f.report_id
            where d.case_id=? and d.revision_id=? and f.finding_id=? and f.needs_action
              and not exists(select from order_survey_report_documents n where n.previous_id=d.id)
            on conflict do nothing
            """,c.actor.id(),in.reason,c.key,in.report,in.finding)!=1)throw conflict();
        return ApiResponse.ok(true);
    }
}
