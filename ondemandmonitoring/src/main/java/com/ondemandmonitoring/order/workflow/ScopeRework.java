package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Source;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.ManagerProposalDrafts.Kind;

final class ScopeRework {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static void require(boolean valid){
        if(!valid)throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
    record Piece(UUID id,Kind kind,List<UUID> sources,String type,String label,Map<String,Object> geometry,String reason){}
    record Projection(Body body,List<Piece> lineage,List<ScopeOffers.Line> changes){}
    private static Map<String,Object> shape(String value){
        return JSON.readValue(value,new tools.jackson.core.type.TypeReference<Map<String,Object>>(){});
    }
    static boolean needed(ManagerProposalDrafts.Body b){
        return !b.groups().isEmpty()||!b.choices().isEmpty()||b.changes().stream().anyMatch(e->geometry(e.field())||e.field().startsWith("output/"));
    }
    static boolean geometry(String field){return field.equals("area")||field.startsWith("boundary/");}

    static Projection project(JdbcTemplate db,UUID scope,ManagerProposalDrafts.Draft draft,ProposalServices.Result services){
        var original=JSON.readValue(db.queryForObject("select body from order_scope_revisions where id=?",String.class,scope),Body.class);
        var pieces=db.query("""
            select object_id,kind,source_ids,type_code,label,ST_AsGeoJSON(boundary,15),reason
            from order_proposal_object_versions where draft_id=? and version=? order by object_id
            """,(r,i)->new Piece(r.getObject(1,UUID.class),Kind.valueOf(r.getString(2)),
                Arrays.asList((UUID[])r.getArray(3).getArray()),r.getString(4),r.getString(5),shape(r.getString(6)),r.getString(7)),
            draft.id(),draft.version());
        var old=new LinkedHashMap<UUID,Item>();
        original.objects().forEach(o->old.put(o.id(),o));
        var removed=new HashSet<UUID>();
        var lines=new ArrayList<ScopeOffers.Line>();
        var edits=new HashMap<String,String>();
        var area=original.area();
        for(var e:draft.body().changes()){
            require((geometry(e.field())||e.field().startsWith("output/")) && !e.reason().isBlank() && !e.value().isBlank());
            edits.put(e.field(),e.value());
            if(e.field().equals("area"))area=new Area(shape(e.value()),Shape.POLYGON,null,0,area.address());
        }
        for(var p:pieces){
            removed.addAll(p.sources);
            var names=p.sources.stream().map(id->old.get(id).name()).toList();
            require(p.kind==Kind.EXCLUDE||"Polygon".equals(p.geometry.get("type")));
            lines.add(new ScopeOffers.Line("piece/"+p.id,"Đối tượng · "+p.label,String.join(", ",names),
                switch(p.kind){
                    case EXCLUDE -> "Loại khỏi phạm vi";
                    case SPLIT -> "Tách thành ";
                    case MERGE -> "Gộp thành ";
                    case RETYPE -> "Đổi loại thành ";
                    default -> "Thêm ";
                }+(p.kind==Kind.EXCLUDE?"":p.label+" ("+p.type+")"),p.reason));
        }
        var objects=new ArrayList<Item>();
        for(var o:old.values()){
            if(removed.contains(o.id()))continue;
            var boundary=edits.get("boundary/"+o.id());
            var parent=removed.contains(o.parentId())?null:o.parentId();
            objects.add(new Item(o.id(),o.typeCode(),o.name(),o.description(),boundary==null?o.shape():Shape.POLYGON,
                boundary==null?o.geometry():shape(boundary),o.answers(),parent,o.aggregate(),
                removed.contains(o.splitFrom())?null:o.splitFrom(),o.referenceIds()));
        }
        for(var p:pieces)if(p.kind!=Kind.EXCLUDE){
            require(p.label.length()<=150);
            objects.add(new Item(p.id,p.type,p.label,"",Shape.POLYGON,p.geometry,Map.of()));
        }
        require(!objects.isEmpty()&&objects.size()<=50);
        var apps=new ArrayList<Application>();
        var ids=new HashSet<UUID>();
        var custom=new HashSet<UUID>();
        for(var a:original.serviceApplications()){
            if(removed.contains(a.objectId()))continue;
            var ch=draft.body().choices().stream().filter(x->x.application().equals(a.applicationId())).findFirst().orElse(null);
            var suggestion=edits.remove("output/"+a.applicationId());
            if(suggestion!=null){
                require(ch==null && a.outputAdvice() && suggestion.length()<=1000);
                // Keep the advice flag until the customer explicitly selects the deliverables.
                apps.add(new Application(a.applicationId(),a.objectId(),a.sourceType(),a.serviceId(),a.customRequestId(),
                    a.reason(),a.purpose(),a.focusArea(),suggestion,a.notes(),a.outputIds(),a.checklistAdvice(),true,
                    a.focusPoints(),a.referenceIds()));
                ids.add(a.applicationId());
                custom.add(a.customRequestId());
                continue;
            }
            if(ch==null||ch.action()==ProposalServices.Decision.KEEP_EXTRA){
                apps.add(a);ids.add(a.applicationId());custom.add(a.customRequestId());
            }
            if(ch==null)continue;
            var title=services.applications().stream().filter(x->x.id().equals(ch.application())).findFirst().orElseThrow();
            var target=ch.target()==null?"Loại dịch vụ":services.options().get(ch.application()).stream()
                .filter(x->x.id().equals(ch.target())).findFirst().orElseThrow().vi();
            lines.add(new ScopeOffers.Line("service/"+ch.application(),title.label(),title.title(),
                (ch.action()==ProposalServices.Decision.KEEP_EXTRA?"Giữ yêu cầu và thêm ":"")+target,ch.reason()));
            if(ch.target()!=null)apps.add(new Application(ProposalServices.projectedId(scope,ch),a.objectId(),Source.CATALOG,
                ch.target(),null,ch.reason(),a.purpose(),a.focusArea(),a.expectedResult(),a.notes(),List.of(),false,true,List.of(),List.of()));
        }
        require(edits.keySet().stream().noneMatch(field->field.startsWith("output/")));
        require(lines.size()==pieces.size()+draft.body().choices().size());
        boolean adviceOnly=pieces.isEmpty() && edits.isEmpty() && draft.body().choices().isEmpty();
        var next=new Body(Step.OBJECTS,original.catalogVersion(),area,objects,adviceOnly?original.reasons():Map.of(),2,original.serviceConfigVersion(),apps,
            original.customServiceRequests().stream().filter(x->custom.contains(x.requestId())).toList(),
            original.pairReasons().stream().filter(x->ids.contains(x.a())&&ids.contains(x.b())).toList());
        require(JSON.writeValueAsBytes(next).length<=950000);
        return new Projection(next,pieces,lines);
    }
}
