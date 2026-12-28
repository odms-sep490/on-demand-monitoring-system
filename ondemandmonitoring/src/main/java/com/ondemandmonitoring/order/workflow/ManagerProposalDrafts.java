package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.draft.OsmSearch;
import com.ondemandmonitoring.order.workflow.ProposalServices.Choice;
import org.locationtech.jts.geom.Polygon;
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
@PreAuthorize("hasRole('MANAGER')")
@RequestMapping("/api/order-intake/{id}/plan")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.review-enabled","odms.order-v2.proposal-enabled"},havingValue="true")
@RequiredArgsConstructor
public class ManagerProposalDrafts {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService workflow;
    private final MonitoringAreaService areas;
    private final Optional<OsmSearch> osm;
    private final com.ondemandmonitoring.order.objectservice.ObjectServiceRepository services;
    private final Optional<com.ondemandmonitoring.order.objectservice.ChecklistPreview> engine;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public enum Impact { INTERNAL,NORMALIZATION,MATERIAL,BLOCKING }
    public record Edit(@NotBlank @Size(max=100) String field,@NotNull @Size(max=65536) String value,
                       @NotNull @Size(max=500) String reason,@NotNull Impact impact){}
    public enum Kind {MANUAL,OSM,SPLIT,MERGE,EXCLUDE,RETYPE}
    public record Group(@NotNull UUID id,@NotNull Kind kind,@NotNull @Size(max=50) List<@NotNull UUID> sources,
        @NotBlank @Size(max=150) String name,@Size(max=48) String code,@NotBlank @Size(max=500) String reason,
        @Size(max=65536) String geometry,UUID job,@Size(max=120) String osmKey,int parts,String axis){}
    public record Body(@NotNull @Size(max=3000) String internal,@NotNull @Size(max=500) List<@NotNull @Valid Edit> changes,
                       @Size(max=50) List<@NotNull @Valid Group> groups,
                       @Size(max=100) List<@NotNull @Valid Choice> choices){
        public Body {if(groups==null)groups=List.of();if(choices==null)choices=List.of();}
        public Body(String note,List<Edit> edits,List<Group> groups){this(note,edits,groups,List.of());}
        public Body(String note,List<Edit> edits){this(note,edits,List.of());}
    }
    public record Write(@NotNull UUID scope,UUID draft,@PositiveOrZero long version,@NotNull @Valid Body body){}
    public record Restore(@NotNull UUID scope,@NotNull UUID draft,long version,long checkpoint){}
    public record Field(String key,String label,String original,int limit){}
    public record Draft(UUID id,long version,Impact impact,Body body){}
    public record Page(UUID scope,long checklist,List<Field> fields,Draft draft,List<Long> checkpoints,boolean reworkAvailable){}
    private record Context(String order,String manager,UUID scope,long checklist){}
    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void require(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private Context context(String id,UUID scope){
        if(!workflow.readable())throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var u=users.getCurrentUser();
        var s=workflow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        if(u.getRole().getCode()!=RoleCode.MANAGER || !u.getId().equals(s.manager())||
            db.queryForList("select u.id from users u join roles r on r.role_id=u.role_id where u.id=? and u.is_active and r.is_active and r.code='MANAGER' for share of u,r",u.getId()).isEmpty())
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        if(s.stage()!=Stage.SCOPE_PREPARATION)throw conflict();
        return db.query("""
            select o.checklist_revision from orders o join order_scope_heads h on h.order_id=o.id
            where o.id=? and h.current_id=? for share of h
            """,(r,i)->new Context(id,u.getId(),scope,r.getLong(1)),id,scope).stream().findFirst().orElseThrow(ManagerProposalDrafts::conflict);
    }
    private List<Field> fields(Context c){
        return db.query("""
            select 'address','Địa chỉ',coalesce(r.body->'area'->>'address',o.address,''),1000
             from order_scope_revisions r join orders o on o.id=r.order_id where r.id=?
            union all select 'area','Khu vực',ST_AsGeoJSON(area,15),65536 from order_scope_revisions where id=?
            union all select 'name/'||object_id,item->>'name',coalesce(item->>'name',''),150 from order_monitoring_object_versions where revision_id=?
            union all select 'description/'||object_id,item->>'name',coalesce(item->>'description',''),1000 from order_monitoring_object_versions where revision_id=?
            union all select 'boundary/'||object_id,item->>'name',ST_AsGeoJSON(boundary,15),65536 from order_monitoring_object_versions
                where revision_id=? and GeometryType(boundary)='POLYGON'
            union all select 'purpose/'||a.application_id,concat(v.item->>'name',' · ',coalesce(
                r.service_snapshot->'applications'->(a.application_id::text)->'service'->>'nameVi',left(a.application_id::text,8))),
                coalesce(a.application->>'purpose',''),500 from order_object_services a join order_scope_revisions r on r.id=a.revision_id
                join order_monitoring_object_versions v on v.revision_id=a.revision_id and v.object_id=a.object_id where a.revision_id=?
            union all select 'output/'||a.application_id,concat('Tư vấn đầu ra · ',v.item->>'name',' · ',
                r.service_snapshot->'applications'->(a.application_id::text)->'service'->>'nameVi'),
                coalesce(a.application->>'expectedResult',''),1000
                from order_object_services a join order_scope_revisions r on r.id=a.revision_id
                join order_monitoring_object_versions v on v.revision_id=a.revision_id and v.object_id=a.object_id
                where a.revision_id=? and a.application->>'outputAdvice'='true' and ?
            union all select 'task/'||i.object_id||'/'||i.item_key,concat(v.item->>'name',' · ',i.content),i.content,1000
             from order_checklist_items i join order_monitoring_object_versions v on v.revision_id=i.scope_revision_id and v.object_id=i.object_id
             where i.scope_revision_id=? and i.item_key is not null
            order by 1
            """,(r,i)->new Field(r.getString(1),r.getString(2),r.getString(3),r.getInt(4)),
            c.scope,c.scope,c.scope,c.scope,c.scope,c.scope,c.scope,workflow.supportsRework(),c.scope);
    }
    private Draft current(Context c){
        return db.query("""
            select id,version,impact,body from order_manager_proposal_drafts
            where order_id=? and scope_id=? and checklist_revision=? and superseded_at is null
            """,(r,i)->new Draft(r.getObject(1,UUID.class),r.getLong(2),Impact.valueOf(r.getString(3)),
                JSON.readValue(r.getString(4),Body.class)),c.order,c.scope,c.checklist).stream().findFirst().orElse(
                    new Draft(null,0,Impact.INTERNAL,new Body("",List.of())));
    }
    @GetMapping
    @Transactional
    public ApiResponse<Page> read(@PathVariable String id,@RequestParam UUID scope){
        var c=context(id,scope);
        var draft=current(c);
        return ApiResponse.ok(new Page(scope,c.checklist,fields(c),draft,checkpoints(draft),workflow.supportsRework()));
    }
    private List<Long> checkpoints(Draft draft){
        return db.queryForList("select version from order_manager_proposal_checkpoints where draft_id=? order by version desc",Long.class,draft.id);
    }
    private static String normalize(String s){return s.strip().replaceAll("\\s+"," ");}
    private static Polygon parse(String geo){
        try{
            var polygon=MonitoringAreaService.parse(JSON.readValue(geo,Map.class));
            require(polygon.getNumPoints()<=1000);
            return polygon;
        }catch(RuntimeException ex){throw new ApiException(ErrorCode.INVALID_REQUEST);}
    }
    @GetMapping("/types")
    @Transactional
    public ApiResponse<List<Map<String,Object>>> types(@PathVariable String id,@RequestParam UUID scope){
        context(id,scope);
        return ApiResponse.ok(db.queryForList("select code,name_vi,name_en from monitoring_object_types where active and allow_manual order by display_order,code"));
    }
    public record Lookup(@NotNull UUID scope,@NotBlank @Size(max=65536) String area,UUID job,@Min(0) @Max(500) int page){}
    @PostMapping("/osm")
    @Transactional
    public ApiResponse<OsmSearch.Page> search(@PathVariable String id,@Valid @RequestBody Lookup in){
        context(id,in.scope);
        var area=parse(in.area);
        require(areas.checkRegion(area).errors().isEmpty());
        return ApiResponse.ok(osm.orElseThrow(ManagerProposalDrafts::conflict).proposal(area,in.job,in.page));
    }
    @PostMapping("/services")
    @Transactional
    public ApiResponse<ProposalServices.Result> servicePreview(@PathVariable String id,@Valid @RequestBody Write in){
        var c=context(id,in.scope);
        check(current(c),in.draft,in.version);
        var affected=new HashSet<UUID>();
        in.body.groups.forEach(g->affected.addAll(g.sources));
        return ApiResponse.ok(new ProposalServices(db,c.scope,services,engine.orElseThrow(ManagerProposalDrafts::conflict)).inspect(in.body.choices,affected));
    }
    ScopeRework.Projection project(String id,UUID scope,Draft draft){
        var c=context(id,scope);
        validate(c,draft.body,fields(c),draft,false,false);
        var result=draft.body.choices.isEmpty()?null:servicePreview(id,new Write(scope,draft.id,draft.version,draft.body)).getData();
        if(result!=null)require(result.calculation().blockers().isEmpty());
        return ScopeRework.project(db,scope,draft,result);
    }
    private Body validate(Context c,Body input,List<Field> fields,Draft old,boolean preview,boolean restore){
        require(JSON.writeValueAsBytes(input).length<=1048576);
        var allowed=new HashMap<String,Field>();
        for(var f:fields)allowed.put(f.key,f);
        var edits=new ArrayList<Edit>();
        var shapes=new HashMap<String,String>();
        for(var e:input.changes){
            var f=allowed.remove(e.field);
            require(f!=null && e.value.length()<=f.limit);
            if(e.value.equals(f.original))continue;
            var impact=normalize(e.value).equals(normalize(f.original))?Impact.NORMALIZATION:Impact.MATERIAL;
            if(e.value.isBlank() || e.reason.isBlank())impact=Impact.BLOCKING;
            if(e.field.equals("area") || e.field.startsWith("boundary/")){
                try{
                    var polygon=MonitoringAreaService.parse(JSON.readValue(e.value,Map.class));
                    require(polygon.getNumPoints()<=1000);
                    if(e.field.equals("area"))require(areas.checkRegion(polygon).errors().isEmpty());
                    shapes.put(e.field,e.value);
                }catch(RuntimeException ex){throw new ApiException(ErrorCode.INVALID_REQUEST);}
                // Changes to survey geometry always need reassessment before publication.
                impact=Impact.BLOCKING;
            }
            for(var prev:old.body.changes)if(prev.field.equals(e.field) && prev.value.equals(e.value)
                    && !prev.reason.isBlank() && prev.impact.compareTo(impact)>0)impact=prev.impact;
            edits.add(new Edit(e.field,e.value,e.reason,e.impact.compareTo(impact)>0?e.impact:impact));
        }
        var used=new HashSet<UUID>();
        var groups=new HashSet<UUID>();
        var keys=new HashSet<String>();
        for(var g:input.groups){
            require(groups.add(g.id));
            for(var source:g.sources)require(used.add(source)&&allowed.containsKey("name/"+source)
                &&!shapes.containsKey("boundary/"+source)&&allowed.containsKey("description/"+source));
            int n=g.sources.size();
            require(switch(g.kind){
                case EXCLUDE,RETYPE -> n==1;
                case MERGE -> n>=2;
                case SPLIT -> n==1 && g.parts>=2 && g.parts<=10 && ("X".equals(g.axis)||"Y".equals(g.axis));
                case MANUAL,OSM -> n==0;
            });
            if(n==0){
                var poly=parse(g.geometry);
                if(g.kind==Kind.OSM){
                    require(g.job!=null && g.osmKey!=null && keys.add(g.osmKey));
                    if(!restore&&!old.body.groups.contains(g)){
                        var area=shapes.containsKey("area")?shapes.get("area"):
                            fields.stream().filter(f->f.key.equals("area")).findFirst().orElseThrow().original;
                        require(osm.orElseThrow(ManagerProposalDrafts::conflict).matchesProposal(parse(area),g.job,g.osmKey,g.code,poly));
                    }
                }
            }else require(g.geometry==null);
            if(g.kind!=Kind.OSM)require(g.job==null && g.osmKey==null);
        }
        if(!input.choices.isEmpty())new ProposalServices(db,c.scope,services,engine.orElseThrow(ManagerProposalDrafts::conflict)).inspect(input.choices,used);
        var result=new Body(input.internal,edits,input.groups,input.choices);
        if(!shapes.isEmpty()||!input.groups.isEmpty()){
            String ops=JSON.writeValueAsString(input.groups);
            require(Boolean.TRUE.equals(db.queryForObject("""
                with pieces as (select * from odms_plan_objects(?,?::jsonb)), kept as (
                 select object_id,coalesce(ST_SetSRID(ST_GeomFromGeoJSON(?::jsonb->>('boundary/'||object_id)),4326),
                       v.boundary) boundary from order_monitoring_object_versions v where revision_id=?
                 and not exists(select from pieces p where v.object_id=any(p.src)))
                select (select count(*) from kept)+(select count(*) from pieces where kind<>'EXCLUDE')
                   between 1 and coalesce((select (settings->>'objectLimit')::int from monitoring_object_settings),50)
                and not exists(select from pieces p left join monitoring_object_types t on t.code=p.code where p.kind<>'EXCLUDE'
                  and (t.code is null or not t.active or (p.kind<>'OSM' and not t.allow_manual)
                    or ST_IsEmpty(shape) or not ST_IsValid(shape) or ST_Area(shape::geography)<=0
                    or ST_Area(shape::geography)<t.min_area_m2 or ST_NPoints(shape)>1000))
                and not exists(select from pieces p join kept k on ST_Equals(p.shape,k.boundary) where p.kind<>'EXCLUDE')
                and not exists(select from kept k join kept l on k.object_id<l.object_id and ST_Equals(k.boundary,l.boundary)
                    where ?::jsonb->>('boundary/'||k.object_id) is not null or ?::jsonb->>('boundary/'||l.object_id) is not null)
                and not exists(select from pieces p join pieces q on q.oid<>p.oid and ST_Equals(p.shape,q.shape)
                    where p.kind<>'EXCLUDE' and q.kind<>'EXCLUDE')
                """,Boolean.class,c.scope,ops,JSON.writeValueAsString(shapes),c.scope,
                    JSON.writeValueAsString(shapes),JSON.writeValueAsString(shapes))));
            if(!preview)require(deltas(c,result).stream().noneMatch(Delta::outside));
        }
        return result;
    }
    public record Delta(String field,double added,double removed,boolean outside,int services,int tasks,int points,
                        String label,String geometry,String source,int pointsToReview,int surveyedServices,
                        boolean accessReview){}
    @PostMapping("/preview")
    @Transactional
    public ApiResponse<List<Delta>> preview(@PathVariable String id,@Valid @RequestBody Write in){
        var c=context(id,in.scope);
        var old=current(c);
        check(old,in.draft,in.version);
        return ApiResponse.ok(deltas(c,validate(c,in.body,fields(c),old,true,false)));
    }
    private List<Delta> deltas(Context c,Body body){
        var shapes=new HashMap<String,String>();
        for(var e:body.changes)if(e.field.equals("area")||e.field.startsWith("boundary/"))shapes.put(e.field,e.value);
        return db.query("""
            with proposed as (select ?::jsonb changes), region as (
              select r.id,r.area,coalesce(ST_SetSRID(ST_GeomFromGeoJSON(proposed.changes->>'area'),4326),r.area) updated,proposed.changes
              from order_scope_revisions r,proposed where r.id=?),
            pieces as (select * from odms_plan_objects(?,?::jsonb)), features as (
              select id,null::uuid object_id,'area' k,area original,updated revised,updated region,null::text label,'AREA' source from region
              union all
              select r.id,v.object_id,'boundary/'||v.object_id,v.boundary,
                case when exists(select from pieces where v.object_id=any(src)) then ST_GeomFromText('POLYGON EMPTY',4326)
                else coalesce(ST_SetSRID(ST_GeomFromGeoJSON(r.changes->>('boundary/'||v.object_id)),4326),v.boundary) end,
                r.updated,v.item->>'name','ORIGINAL'
              from region r join order_monitoring_object_versions v on v.revision_id=r.id)
            , combined as (select * from features union all
              select r.id,null::uuid,'new/'||oid,ST_GeomFromText('POLYGON EMPTY',4326),shape,r.updated,p.label,kind
              from region r,pieces p where kind<>'EXCLUDE')
            select k,ST_Area(ST_Difference(revised,original)::geography),ST_Area(ST_Difference(original,revised)::geography),
              not ST_IsEmpty(revised) and not ST_Covers(region,revised),
              (select count(*) from order_object_services a where a.revision_id=f.id and a.object_id=f.object_id),
              (select count(*) from order_checklist_items i where i.scope_revision_id=f.id and i.object_id=f.object_id),
              (select count(*) from order_monitoring_poi_versions p where p.revision_id=f.id and p.object_id=f.object_id),
              label,case when not ST_IsEmpty(revised) then ST_AsGeoJSON(revised,15) end,source,
              (select count(*) from order_monitoring_poi_versions p where p.revision_id=f.id and p.object_id=f.object_id
                 and (p.location is null or ST_IsEmpty(revised) or not ST_Covers(revised,p.location))),
              (select count(*) from order_survey_targets t where t.object_id=f.object_id and t.case_id=(
                select c.id from order_survey_cases c where c.scope_id=f.id order by c.created_at desc,c.id limit 1)),
              not ST_Equals(original,revised)
            from combined f where k='area' or not ST_Covers(region,revised) or not ST_Equals(original,revised) order by k
            """,(r,i)->new Delta(r.getString(1),r.getDouble(2),r.getDouble(3),r.getBoolean(4),r.getInt(5),r.getInt(6),r.getInt(7),
                r.getString(8),r.getString(9),r.getString(10),r.getInt(11),r.getInt(12),r.getBoolean(13)),
            JSON.writeValueAsString(shapes),c.scope,c.scope,JSON.writeValueAsString(body.groups));
    }
    private static void check(Draft draft,UUID id,long version){
        if(!Objects.equals(draft.id,id)||draft.version!=version)throw conflict();
    }
    @PutMapping
    @Transactional
    public ApiResponse<Page> save(@PathVariable String id,@Valid @RequestBody Write in){
        var c=context(id,in.scope);
        var old=current(c);
        check(old,in.draft,in.version);
        return write(c,old,in.body,false);
    }
    public enum Decision {CUSTOMER,MANAGER,CUSTOM}
    public record Compare(UUID field,String key,String label,String base,String customer,String manager,boolean conflict){}
    public record Merge(@NotNull UUID scope,UUID draft,long version,@NotNull UUID field,@NotNull Decision decision,
        @NotBlank @Size(max=500) String reason,@Size(max=1000) String custom){}
    private List<Compare> comparisons(Context c,Draft old){
        var values=new HashMap<String,String>();
        for(var e:old.body.changes)values.put(e.field,e.value);
        return db.query("""
            select f.id,f.target,f.label,f.original,f.reply from order_supplement_fields f
              where f.scope_id=? and f.order_id=? and f.state='ACCEPTED' and f.response_type='CORRECTION'
              and f.response_kind in ('SUBMIT','ALTERNATIVE')
              and not exists(select from order_supplement_fields n where n.previous_id=f.id)
              and not exists(select from order_supplement_merges m where m.field_id=f.id and m.draft_id=?)
              order by f.target
            """,(r,i)->{
                var base=r.getString(4);
                var customer=r.getString(5);
                var manager=values.getOrDefault(r.getString(2),base);
                return new Compare(r.getObject(1,UUID.class),r.getString(2),r.getString(3),base,customer,manager,
                    !manager.equals(base)&&!customer.equals(base)&&!customer.equals(manager));
            },c.scope,c.order,old.id);
    }
    @GetMapping("/responses")
    @Transactional
    public ApiResponse<List<Compare>> responses(@PathVariable String id,@RequestParam UUID scope){
        var c=context(id,scope);
        return ApiResponse.ok(comparisons(c,current(c)));
    }
    @PostMapping("/merge")
    @Transactional
    public ApiResponse<Page> merge(@PathVariable String id,@RequestBody @Valid Merge in){
        var c=context(id,in.scope);
        var old=current(c);
        check(old,in.draft,in.version);
        var diff=comparisons(c,old).stream().filter(d->d.field.equals(in.field)).findFirst().orElseThrow(ManagerProposalDrafts::conflict);
        var value=switch(in.decision){
            case CUSTOMER->diff.customer;case MANAGER->diff.manager;case CUSTOM->in.custom;
        };
        require(value!=null&&!value.isBlank());
        var edits=new ArrayList<>(old.body.changes);
        edits.removeIf(e->e.field.equals(diff.key));
        edits.add(new Edit(diff.key,value,in.reason,Impact.MATERIAL));
        var result=write(c,old,new Body(old.body.internal,edits,old.body.groups,old.body.choices),false);
        var next=result.getData().draft;
        db.update("""
            insert into order_supplement_merges(draft_id,version,field_id,actor_id,decision,reason,manager_value,merged_value)
            values(?,?,?,?,?,?,?,?)
            """,next.id,next.version,in.field,c.manager,in.decision.name(),in.reason,diff.manager,value);
        return result;
    }
    @PostMapping("/restore")
    @Transactional
    public ApiResponse<Page> restore(@PathVariable String id,@Valid @RequestBody Restore in){
        var c=context(id,in.scope);
        var old=current(c);
        check(old,in.draft,in.version);
        var body=db.query("select body from order_manager_proposal_checkpoints where draft_id=? and version=?",
            (r,i)->JSON.readValue(r.getString(1),Body.class),in.draft,in.checkpoint).stream().findFirst().orElseThrow(ManagerProposalDrafts::conflict);
        return write(c,old,body,true);
    }
    private ApiResponse<Page> write(Context c,Draft old,Body input,boolean restore){
        var fields=fields(c);
        var body=validate(c,input,fields,old,false,restore);
        var impact=body.changes.stream().map(Edit::impact).max(Comparator.naturalOrder()).orElse(Impact.INTERNAL);
        if(!body.groups.isEmpty()||!body.choices.isEmpty())impact=Impact.BLOCKING;
        var json=JSON.writeValueAsString(body);
        if(restore)db.update("update order_manager_proposal_drafts set superseded_at=clock_timestamp() where id=?",old.id);
        if(old.id==null || restore){
            db.update("""
                insert into order_manager_proposal_drafts(id,order_id,scope_id,checklist_revision,actor_id,version,impact,body,restored_from)
                values(gen_random_uuid(),?,?,?,?,1,?,?::jsonb,?)
                """,c.order,c.scope,c.checklist,c.manager,impact.name(),json,old.id);
        }else{
            db.update("""
                insert into order_manager_proposal_checkpoints(draft_id,version,body,actor_id)
                select id,version,body,actor_id from order_manager_proposal_drafts where id=?
                """,old.id);
            db.update("delete from order_manager_proposal_checkpoints where draft_id=? and version<=?",old.id,old.version-10);
            db.update("""
                update order_manager_proposal_drafts set version=version+1,updated_at=clock_timestamp(),actor_id=?,impact=?,body=?::jsonb where id=?
                """,c.manager,impact.name(),json,old.id);
        }
        var draft=current(c);
        for(var choice:body.choices)db.update("""
            insert into order_proposal_service_changes(draft_id,version,scope_id,object_id,application_id,action,target_id,reason)
            select ?,?,revision_id,object_id,application_id,?,?,? from order_object_services where revision_id=? and application_id=?
            """,draft.id,draft.version,choice.action().name(),choice.target(),choice.reason(),c.scope,choice.application());
        if(!body.groups.isEmpty())db.update("""
            insert into order_proposal_object_versions(draft_id,version,group_id,object_id,source_ids,kind,type_code,label,boundary,reason,osm_key)
            select ?,?,gid,oid,src,kind,code,label,shape,why,osm from odms_plan_objects(?,?::jsonb)
            """,draft.id,draft.version,c.scope,JSON.writeValueAsString(body.groups));
        return ApiResponse.ok(new Page(c.scope,c.checklist,fields,draft,checkpoints(draft),workflow.supportsRework()));
    }
}
