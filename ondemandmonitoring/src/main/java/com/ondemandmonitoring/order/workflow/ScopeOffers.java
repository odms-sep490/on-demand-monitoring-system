package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.ScopeRepository;
import com.ondemandmonitoring.role.enumeration.RoleCode;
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
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-offers/{id}")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.review-enabled","odms.order-v2.proposal-enabled",
    "odms.order-v2.confirmation-enabled","odms.order-v2.offer-enabled"},havingValue="true")
@PreAuthorize("hasAnyRole('CUSTOMER','MANAGER')")
@RequiredArgsConstructor
public class ScopeOffers {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService flow;
    private final WorkflowFeatures flags;
    private final ManagerProposalDrafts plans;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final String STATEMENT="Tôi xác nhận phạm vi và các thay đổi của phiên bản này. Đây chưa phải chấp nhận báo giá.";
    private record Context(State state,Actor actor,boolean manager,UUID scope,long checklist){}
    public record Answer(@NotBlank @Size(max=100) String field,@NotBlank @Size(max=1000) String text){}
    public record Explanation(String field,String label,Decision decision,String note,String text){}
    public record Publish(@NotNull UUID scope,UUID draft,long version,@Future @NotNull Instant due,boolean unchanged,
                          UUID respondingTo,@Size(max=500) List<@Valid @NotNull Answer> answers){
        public Publish(UUID scope,UUID draft,long version,Instant due,boolean unchanged){this(scope,draft,version,due,unchanged,null,List.of());}
        public Publish(UUID scope,UUID draft,long version,Instant due){this(scope,draft,version,due,false);}
    }
    public record Line(String field,String label,String original,String proposed,String reason){}
    public record Dependency(List<String> parents,String fingerprint){}
    public enum Decision {ACCEPT,ORIGINAL,CHANGE,ALTERNATIVE,QUESTION,REMOVE}
    public record Vote(@NotBlank @Size(max=100) String field,@NotNull Decision decision,@NotNull @Size(max=1000) String note,
                       UUID sourceOffer){
        public Vote(String field,Decision decision,String note){this(field,decision,note,null);}
    }
    public record Reply(@NotNull UUID offer,long version,@NotEmpty @Size(max=500) List<@NotNull @Valid Vote> votes,boolean submit){}
    public record Close(@NotNull UUID offer,long version,@NotBlank String fingerprint,boolean confirmed,@Size(max=500) String reason){}
    public record GeometryPair(String original,String proposed){}
    public record Published(UUID id,UUID scope,long checklist,int number,long version,String status,Instant due,String fingerprint,
                            List<Line> changes,List<Vote> submitted,List<Vote> drafts,String statement,String reason,boolean live,
                            UUID previousId,List<Vote> reusable,List<Explanation> explanations,Map<String,Dependency> dependencies,
                            UUID lastRespondedId,UUID lastConfirmedId,GeometryPair geometry,boolean canRework,boolean canSign){}
    private static final String REWORK="Tôi đồng ý mở bản nháp để rà soát lại đối tượng, dịch vụ và checklist. Đơn hiện tại chỉ thay đổi sau khi gửi lại.";
    private static boolean rework(Published offer){return offer.changes.stream().anyMatch(l->"rework".equals(l.field));}
    private static ApiException stale(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void check(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void permit(boolean ok){if(!ok)throw new ApiException(ErrorCode.ACCESS_DENIED);}
    private Context context(String id){
        if(!flow.readable()||!flags.allows(Action.WITHDRAW_PROPOSAL))throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var s=flow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        var u=users.getCurrentUser();
        var actor=new Actor(u.getId(),u.getRole().getCode());
        boolean manager=actor.role()==RoleCode.MANAGER;
        permit(manager?actor.id().equals(s.manager()):actor.role()==RoleCode.CUSTOMER&&actor.id().equals(s.customer()));
        return db.query("""
            select h.current_id,o.checklist_revision from order_scope_heads h join orders o on o.id=h.order_id
            join users u on u.id=? and u.is_active join roles r on r.role_id=u.role_id and r.is_active and r.code=?
            where h.order_id=? for share of h,u,r
            """,(r,i)->new Context(s,actor,manager,r.getObject(1,UUID.class),r.getLong(2)),actor.id(),actor.role().name(),id)
            .stream().findFirst().orElseThrow(()->new ApiException(ErrorCode.ACCESS_DENIED));
    }
    private Published read(Context c,UUID key){
        return db.query("""
            select o.id,o.scope_id,o.checklist_revision,o.version,s.version,s.state,coalesce(d.due_at,o.expires_at),o.fingerprint,
            o.proposed,s.reason,d.review_at is null and coalesce(d.due_at,o.expires_at)>clock_timestamp(),o.previous_id,o.answers,o.dependencies,
            (select prior.id from order_scope_offers prior where prior.order_id=o.order_id and prior.version<o.version
              and exists(select from order_scope_offer_replies sent where sent.offer_id=prior.id and sent.submitted)
              order by prior.version desc limit 1),
            (select prior.id from order_scope_offers prior join order_scope_confirmations ack on ack.offer_id=prior.id
              and ack.fingerprint=prior.fingerprint where prior.order_id=o.order_id and prior.version<o.version
              order by prior.version desc limit 1)
            from order_scope_offers o join order_scope_offer_states s on s.offer_id=o.id
            left join odms_workflow_deadlines d on d.order_id=o.order_id and d.request_id=o.id
            where o.order_id=? and (?::uuid is null or o.id=?) order by o.version desc limit 1
            """,(r,i)->{
            var id=r.getObject(1,UUID.class);
            var submitted=new ArrayList<Vote>();
            var drafts=new ArrayList<Vote>();
            db.query("""
                select distinct on(target) target,decision,note,submitted,source_offer from order_scope_offer_replies
                where offer_id=? and (submitted or not ?) order by target,version desc
                """,rs->{var v=new Vote(rs.getString(1),Decision.valueOf(rs.getString(2)),rs.getString(3),rs.getObject(5,UUID.class));
                    if(rs.getBoolean(4))submitted.add(v);else drafts.add(v);},id,c.manager);
            boolean live=id.equals(c.state.requestId())&&c.scope.equals(r.getObject(2,UUID.class))&&c.checklist==r.getLong(3)
                &&r.getString(6).equals("OPEN")&&r.getBoolean(11);
            var changes=Arrays.asList(JSON.readValue(r.getString(9),Line[].class));
            boolean rebuild=changes.stream().anyMatch(l->"rework".equals(l.field));
            return new Published(id,r.getObject(2,UUID.class),r.getLong(3),r.getInt(4),r.getLong(5),r.getString(6),
                r.getTimestamp(7).toInstant(),r.getString(8),changes,
                submitted,drafts,rebuild?REWORK:STATEMENT,r.getString(10),live,r.getObject(12,UUID.class),
                live&&!c.manager&&!rebuild?db.query("""
                    select target,note,source_offer from odms_reusable_offer_votes where offer_id=? and actor_id=? order by target
                    """,(row,index)->new Vote(row.getString(1),Decision.ACCEPT,row.getString(2),row.getObject(3,UUID.class)),
                    id,c.actor.id()):List.of(),Arrays.asList(JSON.readValue(r.getString(13),Explanation[].class)),
                r.getString(14)==null?Map.of():JSON.readValue(r.getString(14),
                    new tools.jackson.core.type.TypeReference<Map<String,Dependency>>(){}),
                r.getObject(15,UUID.class),r.getObject(16,UUID.class),rebuild?geometry(id):null,
                rebuild&&flow.supportsRework()&&!c.manager&&live,!rebuild&&flags.filesEnabled("CONFIRMATION")&&live&&c.manager);
        },c.state.orderId(),key,key).stream().findFirst().orElse(null);
    }
    private GeometryPair geometry(UUID offer){
        return db.queryForObject("""
            select jsonb_build_object('type','GeometryCollection','geometries',
               jsonb_build_array(ST_AsGeoJSON(s.area,15)::jsonb) ||
               coalesce((select jsonb_agg(ST_AsGeoJSON(v.boundary,15)::jsonb order by v.sort_index)
               from order_monitoring_object_versions v where v.revision_id=s.id),'[]'::jsonb)),
              jsonb_build_object('type','GeometryCollection','geometries',
               jsonb_build_array(f.snapshot#>'{area,coverageArea}') ||
               coalesce((select jsonb_agg(x->'geometry') from jsonb_array_elements(f.snapshot->'objects') x
                 where x->'geometry'->>'type'='Polygon'),'[]'::jsonb))
            from order_scope_rework f join order_scope_offers p on p.id=f.offer_id
            join order_scope_revisions s on s.id=p.scope_id where f.offer_id=?
            """,(r,i)->new GeometryPair(r.getString(1),r.getString(2)),offer);
    }
    private void ready(Context c){
        ready(db,c.state.orderId(),c.scope);
    }
    static void ready(JdbcTemplate db,String order,UUID scope){
        check(Boolean.TRUE.equals(db.queryForObject("""
            select not exists(select from order_stop_requests where order_id=?)
            and not exists(select from order_supplement_fields f where f.scope_id=? and f.stage_gate<>'NONE'
              and f.state in ('OPEN','SENT','REVISION') and not exists(select from order_supplement_fields n where n.previous_id=f.id))
            and not exists(select from order_survey_targets t where t.case_id=(select id from order_survey_cases
              where scope_id=? order by created_at desc limit 1) and t.decision in ('REQUIRED','RECOMMENDED') and not odms_report_ready(t.case_id))
            """,Boolean.class,order,scope,scope)));
    }
    private void move(Context c,Action action,UUID offer,Instant due){
        var s=c.state;
        flow.advance(UUID.randomUUID(),new Command(s.orderId(),s.orderVersion(),s.workflowVersion(),action,offer,null,null,null),due,(locked,command)->{});
    }
    @GetMapping
    @Transactional
    public ApiResponse<Published> page(@PathVariable String id,@RequestParam(required=false) UUID offer){
        return ApiResponse.ok(read(context(id),offer));
    }
    @GetMapping(value="/{offer}/proposal.pdf",produces="application/pdf")
    public org.springframework.http.ResponseEntity<byte[]> proposal(@PathVariable String id,@PathVariable UUID offer)
            throws java.io.IOException {
        var version=read(context(id),offer);
        if(version==null)throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        return pdf("proposal-"+offer,ScopeConfirmationPdf.render(id,version,null,null));
    }
    @GetMapping(value="/{offer}/signing.pdf",produces="application/pdf")
    @Transactional
    public org.springframework.http.ResponseEntity<byte[]> signing(@PathVariable String id,@PathVariable UUID offer)
            throws java.io.IOException {
        var c=context(id);
        permit(c.manager&&flags.filesEnabled("CONFIRMATION"));
        var version=read(c,offer);
        if(version==null||!version.live||rework(version))throw stale();
        ready(c);
        return pdf("signing-"+offer,ScopeConfirmationPdf.render(id,version,null,null,true));
    }
    @GetMapping(value="/{offer}/confirmation.pdf",produces="application/pdf")
    public org.springframework.http.ResponseEntity<byte[]> confirmation(@PathVariable String id,@PathVariable UUID offer)
            throws java.io.IOException {
        var c=context(id);
        var version=read(c,offer);
        if(version==null||!"CONFIRMED".equals(version.status))throw stale();
        var receipt=db.queryForMap("""
            select confirmed_at,statement from order_scope_confirmations
            where offer_id=? and customer_id=? and fingerprint=?
            """,version.id,c.state.customer(),version.fingerprint);
        var bytes=ScopeConfirmationPdf.render(id,version,((java.sql.Timestamp)receipt.get("confirmed_at")).toInstant(),
            (String)receipt.get("statement"));
        return pdf("scope-"+offer,bytes);
    }
    static org.springframework.http.ResponseEntity<byte[]> pdf(String name,byte[] bytes){
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
            .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
            .header("Content-Disposition","attachment; filename=\""+name+".pdf\"").body(bytes);
    }

    private List<Explanation> explain(Published previous,Publish request){
        var answers=new HashMap<String,String>();
        if(request.answers!=null)for(var a:request.answers)
            check(!a.text.isBlank()&&answers.putIfAbsent(a.field,a.text.strip())==null);
        if(previous==null||!"CHANGES".equals(previous.status)){
            check(request.respondingTo==null&&answers.isEmpty());
            return List.of();
        }
        if(!previous.id.equals(request.respondingTo))throw stale();
        var result=new ArrayList<Explanation>();
        var names=new HashMap<String,String>();
        previous.changes.forEach(line->names.put(line.field,line.label));
        for(var v:previous.submitted)if(v.decision!=Decision.ACCEPT){
            var text=answers.remove(v.field);
            check(text!=null&&names.containsKey(v.field));
            result.add(new Explanation(v.field,names.get(v.field),v.decision,v.note,text));
        }
        check(answers.isEmpty());
        return result;
    }
    @PostMapping
    @Transactional
    public ApiResponse<Published> publish(@PathVariable String id,@Valid @RequestBody Publish request){
        var c=context(id);
        permit(c.manager);
        var page=plans.read(id,request.scope).getData();
        var d=page.draft();
        if(!Objects.equals(request.draft,d.id())||request.version!=d.version())throw stale();
        boolean rebuild=ScopeRework.needed(d.body());
        check(rebuild?flow.supportsRework()&&!request.unchanged:
            d.impact()!=ManagerProposalDrafts.Impact.BLOCKING&&request.unchanged==d.body().changes().isEmpty());
        var projection=rebuild?plans.project(id,c.scope,d):null;
        ready(c);
        check(plans.responses(id,c.scope).getData().isEmpty());
        if(d.id()==null){
            d=plans.save(id,new ManagerProposalDrafts.Write(c.scope,null,0,d.body())).getData().draft();
        }
        var fields=new HashMap<String,ManagerProposalDrafts.Field>();
        page.fields().forEach(f->fields.put(f.key(),f));
        var changes=new ArrayList<Line>();
        if(request.unchanged){
            var label="Phạm vi đã gửi · Checklist V"+c.checklist;
            changes.add(new Line("original","Giữ nguyên phạm vi đã gửi",label,label,
                "Manager đề nghị giữ nguyên khu vực, đối tượng, dịch vụ và checklist. Vui lòng đối chiếu đơn trước khi xác nhận."));
        }
        for(var e:d.body().changes()){
            var f=fields.get(e.field());
            check(f!=null&&!e.reason().isBlank()&&!e.value().isBlank()&&(rebuild||!ScopeRework.geometry(e.field())));
            if(ScopeRework.geometry(e.field())){
                var size=db.queryForMap("""
                    select round(ST_Area(ST_SetSRID(ST_GeomFromGeoJSON(?),4326)::geography)::numeric,2) old,
                           round(ST_Area(ST_SetSRID(ST_GeomFromGeoJSON(?),4326)::geography)::numeric,2) revised
                    """,f.original(),e.value());
                changes.add(new Line(e.field(),f.label(),size.get("old")+" m²",size.get("revised")+" m²",e.reason()));
            }else changes.add(new Line(e.field(),f.label(),f.original(),e.value(),e.reason()));
        }
        if(rebuild){
            changes.addAll(projection.changes());
            changes.add(new Line("rework","Rà soát lại phạm vi","Bản đã gửi","Tạo nháp cập nhật",
                "Kiểm tra lại dịch vụ, checklist, POI và tài liệu trước khi gửi. Khối lượng và chi phí có thể thay đổi."));
        }
        var previous=read(c,null);
        var explanations=explain(previous,request);
        var key=UUID.randomUUID();
        var review=db.queryForObject("select coalesce(max(version),0) from order_checklist_review_events where scope_id=?",Long.class,c.scope);
        var dependencies=rebuild?new TreeMap<String,Dependency>():OfferDependencies.snapshot(db,c.scope,changes);
        if(rebuild){
            var fingerprint=ScopeRepository.digest(projection);
            for(var line:changes)dependencies.put(line.field,new Dependency(line.field.equals("rework")?
                changes.stream().map(Line::field).filter(x->!x.equals("rework")).toList():List.of(),fingerprint));
        }
        var hash=ScopeRepository.digest(List.of(id,c.scope,c.checklist,review,key,changes,explanations,dependencies,rebuild?REWORK:STATEMENT));
        db.update("""
            insert into order_scope_offers(id,order_id,scope_id,checklist_revision,version,previous_id,draft_id,draft_version,
             manager_id,fingerprint,proposed,expires_at,review_version,answers,dependencies)
             values(?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?::jsonb,?::jsonb)
            """,key,id,c.scope,c.checklist,previous==null?1:previous.number+1,previous==null?null:previous.id,d.id(),d.version(),
            c.actor.id(),hash,JSON.writeValueAsString(changes),java.sql.Timestamp.from(request.due),review,
            JSON.writeValueAsString(explanations),JSON.writeValueAsString(dependencies));
        if(rebuild)db.update("insert into order_scope_rework(offer_id,snapshot,lineage) values(?,?::jsonb,?::jsonb)",
            key,JSON.writeValueAsString(projection.body()),JSON.writeValueAsString(projection.lineage()));
        db.update("insert into order_scope_offer_states(offer_id,order_id) values(?,?)",key,id);
        move(c,Action.SEND_PROPOSAL,key,request.due);
        return ApiResponse.ok(read(context(id),key));
    }
    @PostMapping("/reply")
    @Transactional
    public ApiResponse<Published> reply(@PathVariable String id,@Valid @RequestBody Reply request){
        var c=context(id);
        permit(!c.manager);
        var offer=read(c,request.offer);
        if(offer==null||!offer.live||offer.version!=request.version)throw stale();
        var available=new HashSet<String>();
        offer.changes.forEach(line->available.add(line.field));
        offer.submitted.forEach(v->available.remove(v.field));
        for(var v:request.votes)check(available.remove(v.field)&&(!request.submit||v.decision==Decision.ACCEPT||!v.note.isBlank()));
        var eligible=new HashSet<>(offer.reusable);
        var objections=new HashSet<String>();
        for(var v:offer.drafts)if(v.decision!=Decision.ACCEPT)objections.add(v.field);
        for(var v:request.votes){
            if(v.decision==Decision.ACCEPT)objections.remove(v.field);
            else objections.add(v.field);
        }
        for(var v:request.votes)if(v.sourceOffer!=null){
            check(request.submit&&eligible.contains(v));
            var group=offer.dependencies.get(v.field);
            check(group==null||Collections.disjoint(group.parents,objections));
        }
        int inserted=db.update("""
            insert into order_scope_offer_replies(offer_id,version,actor_id,target,decision,note,submitted,source_offer,source_version)
            select ?,?,?,v.field,v.decision,v.note,?,src.source_offer,src.source_version
            from jsonb_to_recordset(?::jsonb) v(field text, decision text, note text, "sourceOffer" uuid)
            left join odms_reusable_offer_votes src on src.offer_id=? and src.actor_id=? and src.target=v.field
              and src.source_offer=v."sourceOffer" and src.note=v.note
            where v."sourceOffer" is null or src.source_offer is not null
            """,offer.id,offer.version+1,c.actor.id(),request.submit,JSON.writeValueAsString(request.votes),offer.id,c.actor.id());
        if(inserted!=request.votes.size())throw stale();
        boolean changes=request.submit&&request.votes.stream().anyMatch(v->v.decision!=Decision.ACCEPT);
        db.update("""
            update order_scope_offer_states set version=version+1,state=case when ? then 'CHANGES' else state end,
            closed_at=case when ? then clock_timestamp() end where offer_id=?
            """,changes,changes,offer.id);
        if(changes)move(c,Action.REQUEST_CHANGES,offer.id,null);
        return ApiResponse.ok(read(context(id),offer.id));
    }
    @PostMapping("/rework")
    @Transactional
    public ApiResponse<UUID> reworkDraft(@PathVariable String id,@Valid @RequestBody Close input){
        var c=context(id);
        permit(!c.manager&&flow.supportsRework());
        var offer=read(c,input.offer);
        if(offer==null||!offer.live||!rework(offer)||offer.version!=input.version||
            !offer.fingerprint.equals(input.fingerprint))throw stale();
        check(input.confirmed&&offer.submitted.size()==offer.changes.size()&&
            offer.submitted.stream().allMatch(v->v.decision==Decision.ACCEPT));
        ready(c);
        var existing=db.queryForList("select draft_id from odms_pending_rework where offer_id=?",UUID.class,offer.id);
        if(!existing.isEmpty())return ApiResponse.ok(existing.getFirst());
        var draft=db.query("""
            insert into order_scope_rework_drafts(offer_id,draft_id,customer_id,offer_version,start_version,previous_body)
            select v.offer_id,d.id,d.user_id,v.version,d.version+1,d.body from odms_live_offline_offers v
            join order_submission_sources s on s.order_id=v.order_id join order_drafts d on d.id=s.draft_id
            where v.offer_id=? and v.version=? and d.order_id=v.order_id and d.user_id=v.customer_id
              and d.base_scope_revision_id=v.scope_id and d.status='CONVERTED'
            on conflict do nothing returning draft_id
            """,(r,i)->r.getObject(1,UUID.class),offer.id,offer.version).stream().findFirst().orElseThrow(ScopeOffers::stale);
        if(db.update("""
            update order_drafts d set status='ACTIVE',schema_version=2,body=p.snapshot,version=version+1,
              updated_at=now(),expires_at=now()+interval '30 days'
            from order_scope_rework p where p.offer_id=? and d.id=? and d.status='CONVERTED'
            """,offer.id,draft)!=1)throw stale();
        db.update("""
            insert into order_draft_object_origins(draft_id,object_id,initial_type,original,osm_key,osm_fetched_at)
            select ?,v.object_id,v.type_code,ST_AsGeoJSON(v.boundary,15)::jsonb,v.osm_key,
              case when v.osm_key is not null then p.issued_at end
            from order_scope_offers p join order_proposal_object_versions v on (v.draft_id,v.version)=(p.draft_id,p.draft_version)
            where p.id=? and v.kind not in ('EXCLUDE','RETYPE') on conflict do nothing
            """,draft,offer.id);
        return ApiResponse.ok(draft);
    }
    @PostMapping("/close")
    @Transactional
    public ApiResponse<Published> close(@PathVariable String id,@Valid @RequestBody Close request){
        var c=context(id);
        var offer=read(c,request.offer);
        if(offer==null||!offer.fingerprint.equals(request.fingerprint))throw stale();
        if(!c.manager&&request.confirmed&&offer.status.equals("CONFIRMED"))return ApiResponse.ok(offer);
        if(!offer.id.equals(c.state.requestId())||!offer.status.equals("OPEN")||offer.version!=request.version)throw stale();
        if(c.manager){
            check(!request.confirmed&&request.reason!=null&&!request.reason.isBlank());
            if(rework(offer)){
                db.update("""
                    insert into order_scope_rework_archives(offer_id,body,version)
                    select r.offer_id,d.body,d.version from order_scope_rework_drafts r join order_drafts d on d.id=r.draft_id
                    where r.offer_id=? and d.base_scope_revision_id=?
                    """,offer.id,c.scope);
                db.update("""
                    update order_drafts d set body=r.previous_body,schema_version=3,status='CONVERTED',
                    version=version+1,updated_at=now() from order_scope_rework_drafts r
                    where r.offer_id=? and d.id=r.draft_id and d.base_scope_revision_id=?
                    """,offer.id,c.scope);
            }
        }else{
            check(!rework(offer));
            check(offer.live&&request.confirmed&&request.reason==null&&offer.changes.size()==offer.submitted.size()
                &&offer.submitted.stream().allMatch(v->v.decision==Decision.ACCEPT));
            ready(c);
            if(!Boolean.TRUE.equals(db.queryForObject("""
                select review_version=(select coalesce(max(version),0) from order_checklist_review_events where scope_id=?)
                from order_scope_offers where id=?
                """,Boolean.class,c.scope,offer.id))) throw stale();
            db.update("insert into order_scope_confirmations(offer_id,customer_id,fingerprint,statement) values(?,?,?,?)",
                offer.id,c.actor.id(),offer.fingerprint,STATEMENT);
        }
        db.update("update order_scope_offer_states set state=?,reason=?,version=version+1,closed_at=clock_timestamp() where offer_id=?",
            c.manager?"WITHDRAWN":"CONFIRMED",request.reason,offer.id);
        move(c,c.manager?Action.WITHDRAW_PROPOSAL:Action.ACCEPT_PROPOSAL,offer.id,null);
        return ApiResponse.ok(read(context(id),offer.id));
    }
}
