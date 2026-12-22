package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;
import static com.ondemandmonitoring.order.objectservice.ObjectServiceContract.*;
import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;

import com.ondemandmonitoring.order.catalog.ObjectCatalog;
import com.ondemandmonitoring.order.draft.OrderDraft.Body;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Build a proposal exclusively from the owner's saved scope and service settings. */
public record BulkSelection(
    @NotNull Mode mode, @NotEmpty @Size(max=50) List<@NotNull UUID> targets,
    @NotEmpty @Size(max=30) List<@NotNull @Valid Key> selections,
    UUID sourceObjectId, boolean replaceCustom,
    @NotNull @Size(max=550) List<@NotNull @Valid Explanation> explanations) {
  public enum Mode { ADD, REMOVE, REPLACE, COPY }
  public record Key(@NotNull Source source,@NotNull UUID id) {
    static Key of(Application a) {
      return new Key(a.sourceType(),a.serviceId()!=null?a.serviceId():a.customRequestId());
    }
  }
  public record Explanation(@NotNull UUID objectId,@NotNull UUID serviceId,UUID otherServiceId,
                            @NotNull @Size(max=500) String reason) {}
  public record Need(UUID objectId,UUID serviceId,UUID otherServiceId) {}
  public record Row(UUID objectId,int added,int existing,int removed,int total,List<Need> needs,
                    Set<Issue> blocked) {}
  public record Summary(List<Row> rows,int orderLimit) {
    boolean allowed() {
      return rows.stream().allMatch(r->r.needs().isEmpty() && r.blocked().isEmpty())
          && rows.stream().anyMatch(r->r.added()+r.removed()>0);
    }
  }
  record Proposal(Body body,Summary summary) {}

  private Application create(OrderDraft saved,UUID target,Key key,Application source,String reason) {
    // Rebuild exactly the same IDs during apply, including pair-reason references.
    var id=UUID.nameUUIDFromBytes((saved.id()+"/"+saved.version()+"/"+target+"/"+key)
        .getBytes(StandardCharsets.UTF_8));
    return new Application(id,target,key.source(),key.source()==Source.CATALOG?key.id():null,
        key.source()==Source.CUSTOM?key.id():null,reason,"","","","",
        source==null?List.of():source.outputIds(),source!=null && source.checklistAdvice(),
        source!=null && source.outputAdvice(),List.of(),List.of());
  }

  Proposal plan(OrderDraft saved,Catalog catalog,ObjectCatalog.Limits photos) {
    var old=saved.body();
    require(old.step()==OrderDraft.Step.SERVICES && catalog.settings().allowBulk(),
        "Chưa cho phép thao tác hàng loạt.");
    var objects=new LinkedHashMap<UUID,OrderDraft.Item>();
    old.objects().forEach(o->objects.put(o.id(),o));
    require(objects.size()>1 && objects.keySet().containsAll(targets)
        && new HashSet<>(targets).size()==targets.size()
        && new HashSet<>(selections).size()==selections.size()
        && (mode==Mode.COPY?objects.containsKey(sourceObjectId)&&!targets.contains(sourceObjectId):sourceObjectId==null)
        && (!replaceCustom||mode==Mode.REPLACE),"Phạm vi hàng loạt không hợp lệ.");
    var requests=new HashMap<UUID,CustomRequest>();
    old.customServiceRequests().forEach(r->requests.put(r.requestId(),r));
    var source=new HashMap<Key,Application>();
    for (var a:old.serviceApplications()) if(a.objectId().equals(sourceObjectId)) source.put(Key.of(a),a);
    for(var key:selections) {
      require(mode!=Mode.COPY||source.containsKey(key),"Dịch vụ không thuộc đối tượng nguồn.");
      require(key.source()==Source.CUSTOM ? requests.containsKey(key.id()) :
          catalog.profiles().stream().anyMatch(p->p.id().equals(key.id())),"Dịch vụ không thuộc nháp hoặc danh mục.");
    }
    var inputs=new HashMap<Need,String>();
    for(var e:explanations) {
      var need=new Need(e.objectId(),e.serviceId(),e.otherServiceId());
      require(inputs.put(need,e.reason().strip())==null,"Trùng lý do.");
    }
    var apps=new ArrayList<>(old.serviceApplications());
    var pairs=new ArrayList<>(old.pairReasons());
    var rows=new ArrayList<Row>();
    var limits=catalog.settings().limits().forCustomerDraft();
    Set<UUID> removedRequests=new HashSet<>();
    for(var target:targets) {
      var item=objects.get(target);
      var existing=new LinkedHashMap<Key,Application>();
      for(var a:old.serviceApplications()) if(a.objectId().equals(target)) existing.put(Key.of(a),a);
      int added=0,removed=0,kept=0;
      var blocked=EnumSet.noneOf(Issue.class);
      var needs=new ArrayList<Need>();
      var fresh=new HashSet<UUID>();
      for(var entry:existing.entrySet()) {
        var key=entry.getKey();
        boolean chosen=selections.contains(key);
        if (mode==Mode.REMOVE?chosen:mode==Mode.REPLACE&&!chosen&&(key.source()==Source.CATALOG||replaceCustom)) {
          var a=entry.getValue();
          apps.remove(a);
          if(a.customRequestId()!=null) removedRequests.add(a.customRequestId());
          pairs.removeIf(p->p.a().equals(a.applicationId())||p.b().equals(a.applicationId()));
          removed++;
        }
      }
      var options=catalog.options(item.typeCode());
      if (mode!=Mode.REMOVE) for(var key:selections) {
        if(existing.containsKey(key)){kept++;continue;}
        String reason="";
        if(key.source()==Source.CATALOG) {
          var option=options.stream().filter(o->o.profile().id().equals(key.id())).findFirst().orElseThrow();
          if(option.compatibility()==Compatibility.REVIEW_REQUIRED) {
            var need=new Need(target,key.id(),null);
            reason=Objects.toString(inputs.remove(need),"");
            if(reason.length()<10) needs.add(need);
          }
          option.check(reason).filter(i->i!=Issue.REASON_REQUIRED).ifPresent(blocked::add);
        }
        var a=create(saved,target,key,source.get(key),reason);
        apps.add(a);
        fresh.add(a.applicationId());
        added++;
      }
      var local=apps.stream().filter(a->a.objectId().equals(target)).toList();
      var files=new HashSet<>(item.referenceIds());
      int custom=0;
      for(var a:local) {
        files.addAll(a.referenceIds());
        if(a.serviceId()==null) {
          custom++;
          files.addAll(requests.get(a.customRequestId()).referenceIds());
          continue;
        }
        for(var b:local) {
          if(b.serviceId()==null || a.serviceId().toString().compareTo(b.serviceId().toString())>=0
              || !(fresh.contains(a.applicationId())||fresh.contains(b.applicationId()))) continue;
          var action=catalog.exception(a.serviceId(),b.serviceId()).map(Rule::action).orElse(null);
          if(action==Action.BLOCK) blocked.add(Issue.COMBINATION_BLOCKED);
          if(action==Action.REQUIRE_REASON) {
            var need=new Need(target,a.serviceId(),b.serviceId());
            var text=Objects.toString(inputs.remove(need),"");
            if(text.length()<10) needs.add(need);
            else pairs.add(new PairReason(target,a.applicationId(),b.applicationId(),text));
          }
        }
      }
      if(local.size()>limits.perObject()||custom>limits.customPerObject()||files.size()>photos.photosPerObject())
        blocked.add(Issue.LIMIT_EXCEEDED);
      rows.add(new Row(target,added,kept,removed,local.size(),needs,blocked));
    }
    require(inputs.isEmpty(),"Lý do không khớp với đích đã chọn.");
    apps.forEach(a->removedRequests.remove(a.customRequestId()));
    var remaining=old.customServiceRequests().stream().filter(r->!removedRequests.contains(r.requestId())).toList();
    var body=new Body(old.step(),old.catalogVersion(),old.area(),old.objects(),old.reasons(),2,
        old.serviceConfigVersion(),apps,remaining,pairs);
    return new Proposal(body,new Summary(rows,limits.perOrder()));
  }
}
