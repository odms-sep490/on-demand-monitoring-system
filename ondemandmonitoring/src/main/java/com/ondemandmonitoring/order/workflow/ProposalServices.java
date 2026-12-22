package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceRepository;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview;
import com.ondemandmonitoring.order.objectservice.ChecklistPois;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract;
import com.ondemandmonitoring.order.objectservice.EvidencePlan;
import com.ondemandmonitoring.order.draft.OrderDraft;
import tools.jackson.databind.json.JsonMapper;
import com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

public final class ProposalServices {
    private final JdbcTemplate db;
    private final UUID scope;
    private final ObjectServiceRepository services;
    private final ChecklistPreview engine;
    private static final JsonMapper JSON=JsonMapper.builder().build();
    public ProposalServices(JdbcTemplate db,UUID scope,ObjectServiceRepository services,ChecklistPreview engine){
        this.db=db;this.scope=scope;this.services=services;this.engine=engine;
    }

    public enum Decision { REMOVE,MAP,KEEP_EXTRA }
    public record Choice(@NotNull UUID application,@NotNull Decision action,UUID target,
                         @NotBlank @Size(max=500) String reason){}
    public record Application(UUID id,UUID object,String label,String type,UUID service,String title){}
    public record Work(UUID object,UUID item,String content,int images,int videos,int seconds,int points,
                       boolean mandatory,List<UUID> sources,int remaining){}
    public record OptionView(UUID id,String vi,String en,Compatibility compatibility){}
    public record Recalculation(EvidencePlan.Totals before,EvidencePlan.Totals after,Set<String> blockers,
                                int consultation,List<ChecklistPreview.Task> proposed){}
    public record Result(List<Application> applications,Map<UUID,List<OptionView>> options,List<Work> tasks,Recalculation calculation){}

    static UUID projectedId(UUID scope,Choice c){
        return UUID.nameUUIDFromBytes((scope+"/"+c.application+"/"+c.target).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private Recalculation calculate(List<Choice> choices,Set<UUID> removed,List<Work> tasks){
        var items=db.query("""
            select item||jsonb_build_object('id',object_id,'typeCode',coalesce(item->>'typeCode','OTHER'),
                   'answers',coalesce(item->'answers','{}'::jsonb))
            from order_monitoring_object_versions where revision_id=? order by sort_index
            """,(r,i)->JSON.readValue(r.getString(1),OrderDraft.Item.class),scope);
        var apps=db.query("""
            select jsonb_build_object('checklistAdvice',false,'outputAdvice',false,'focusPoints','[]'::jsonb,
                'outputIds','[]'::jsonb,'referenceIds','[]'::jsonb)||application from order_object_services where revision_id=?
            """,
            (r,i)->JSON.readValue(r.getString(1),ObjectServiceContract.Application.class),scope);
        var projected=new ArrayList<ObjectServiceContract.Application>();
        for(var app:apps){
            if(!removed.contains(app.applicationId()))projected.add(app);
            for(var c:choices)if(c.application.equals(app.applicationId())&&c.target!=null){
                var key=projectedId(scope,c);
                projected.add(new ObjectServiceContract.Application(key,app.objectId(),ObjectServiceContract.Source.CATALOG,c.target,
                    null,c.reason,app.purpose(),app.focusArea(),app.expectedResult(),app.notes(),List.of(),false,true,List.of(),List.of()));
            }
        }
        var input=new OrderDraft.Body(OrderDraft.Step.SERVICES_READY,1,null,items,Map.of(),2,null,projected,List.of(),List.of());
        var snapshot=db.queryForObject("select snapshot from order_checklist_revisions where scope_revision_id=?",String.class,scope);
        var tree=JSON.readTree(snapshot);
        var selections=new ArrayList<ChecklistPreview.Choice>();
        for(var value:tree.path("choices")){
            var selection=JSON.treeToValue(value,ChecklistPreview.Choice.class);
            if(!removed.contains(selection.applicationId()))selections.add(selection);
        }
        var pois=new ArrayList<ChecklistPois.Poi>();
        for(var value:tree.path("pois")){
            var poi=JSON.treeToValue(value,ChecklistPois.Poi.class);
            var links=poi.links().stream().filter(l->!removed.contains(l.applicationId())).toList();
            if(!links.isEmpty())pois.add(new ChecklistPois.Poi(poi.id(),poi.objectId(),poi.kind(),poi.vertices(),
                poi.description(),poi.floor(),poi.direction(),links));
        }
        var result=engine.load(input,selections,pois);
        var before=new EvidencePlan.Totals(tasks.stream().mapToInt(Work::images).sum(),
            tasks.stream().mapToInt(Work::videos).sum(),tasks.stream().mapToInt(Work::seconds).sum());
        var blockers=new TreeSet<>(result.blocking());
        if(tasks.stream().anyMatch(t->!t.sources.isEmpty()&&t.remaining==0))blockers.add("ORPHAN");
        return new Recalculation(before,result.order().totals(),blockers,result.advice().size(),
            result.tasks().stream().filter(t->t.sources().stream().anyMatch(ChecklistPreview.Source::selected)).toList());
    }

    private static void check(boolean ok){
        if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
    public Result inspect(List<Choice> choices,Set<UUID> changedObjects){
        var apps=db.query("""
            select a.application_id,a.object_id,v.item->>'name',coalesce(v.item->>'typeCode','OTHER'),
                   a.service_id,coalesce(r.service_snapshot->'applications'->(a.application_id::text)->'service'->>'nameVi',
                     a.application->>'purpose',p.name_vi,left(a.application_id::text,8))
            from order_object_services a join order_monitoring_object_versions v
              on a.revision_id=v.revision_id and a.object_id=v.object_id
            join order_scope_revisions r on r.id=a.revision_id left join object_service_profiles p on p.id=a.service_id
            where a.revision_id=? order by v.sort_index,a.application_id
            """,(r,i)->new Application(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),
                r.getObject(5,UUID.class),r.getString(6)),scope);
        var changes=new HashMap<UUID,Choice>();
        for(var ch:choices)check(changes.put(ch.application,ch)==null);
        var options=new HashMap<UUID,List<OptionView>>();
        var removed=new HashSet<UUID>();
        var active=new HashMap<UUID,Set<UUID>>();
        var catalog=services.load();
        var selected=new ArrayList<Application>();
        for(var app:apps){
            var ch=changes.remove(app.id);
            if(app.service==null)options.put(app.id,catalog.options(app.type).stream()
                .filter(o->o.compatibility()!=Compatibility.NOT_SUPPORTED)
                .map(o->new OptionView(o.profile().id(),o.profile().nameVi(),o.profile().nameEn(),o.compatibility())).toList());
            if(ch!=null){
                check(!changedObjects.contains(app.object));
                if(ch.action==Decision.REMOVE){check(ch.target==null);removed.add(app.id);continue;}
                check(app.service==null && ch.target!=null && catalog.options(app.type).stream()
                    .anyMatch(o->o.profile().id().equals(ch.target)&&o.check(ch.reason).isEmpty()));
                selected.add(app);
                if(ch.action==Decision.MAP)removed.add(app.id);
            }
            var set=active.computeIfAbsent(app.object,k->new HashSet<>());
            if(app.service!=null)set.add(app.service);
        }
        check(changes.isEmpty());
        for(var app:apps)check(active.containsKey(app.object));
        for(var app:selected){
            var change=choices.stream().filter(c->c.application.equals(app.id)).findFirst().orElseThrow();
            var set=active.get(app.object);
            check(!set.contains(change.target));
            for(var id:set)catalog.exception(id,change.target).ifPresent(rule->{
                check(rule.action()!=Action.BLOCK);
                if(rule.action()==Action.REQUIRE_REASON)check(change.reason.strip().length()>=10);
            });
            set.add(change.target);
        }
        var limits=catalog.settings().limits();
        int total=0;
        for(var entry:active.entrySet()){
            int count=entry.getValue().size()+(int)apps.stream().filter(a->a.object.equals(entry.getKey())
                &&a.service==null&&!removed.contains(a.id)).count();
            check(count<=limits.perObject());total+=count;
        }
        check(total<=limits.perOrder());
        var tasks=db.query("select * from odms_proposal_work where scope_id=? order by object_id,item_key",(r,i)->{
            var ids=Arrays.asList((UUID[])r.getArray("sources").getArray());
            return new Work(r.getObject("object_id",UUID.class),r.getObject("item_key",UUID.class),r.getString("content"),
                r.getInt("images"),r.getInt("videos"),r.getInt("seconds"),r.getInt("points"),r.getBoolean("mandatory"),
                ids,(int)ids.stream().filter(x->!removed.contains(x)).count());
        },scope);
        return new Result(apps,options,tasks,calculate(choices,removed,tasks));
    }
}
