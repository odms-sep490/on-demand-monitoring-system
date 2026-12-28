package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.ManagerChecklistReview.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import static com.ondemandmonitoring.order.draft.ScopeRepository.*;

/** Phase 5 simulator. The live quote and mission writers must never consume trial rows. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/orders/{order}/scope-revisions/{scope}/checklist-review/readiness")
@PreAuthorize("hasRole('MANAGER') and @orderAuthorizationService.canViewOrder(#order)")
@ConditionalOnExpression("${odms.object-checklists.snapshot-sandbox:false} and ${odms.object-checklists.enabled:false}"
    + " and ${odms.object-checklists.review-enabled:false} and ${odms.object-services.review-enabled:false}"
    + " and ${odms.object-services.read-enabled:false} and (${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false})")
public class ChecklistReadiness {
  private final JdbcTemplate db;
  private final ManagerChecklistReview reviews;
  private final AuthenticatedUserResolver actor;
  @org.springframework.beans.factory.annotation.Value("${odms.object-checklists.trial-waiver-enabled:false}")
  private boolean waiver;

  public enum Check { AREA, WORK, SERVICE, REQUIRED, CUSTOM, DUPLICATES, MEDIA, DURATION, POI,
    CRITERIA, GUIDANCE, ADVICE, SUPPLEMENT, SURVEY, CONSENT, VERSION, MANAGER }
  public enum Survey { UNKNOWN, VISITED, WAIVED }
  public record Simulation(Survey survey,String reason,boolean serviceClarified,List<String> consent) {}
  public record Command(long version,Simulation simulation,String confirm) {}
  public record Condition(Check code,boolean passed,List<String> targets,String path) {}
  public record Work(String key,UUID objectId,List<String> members,List<JsonNode> inputs,
                     Output output,String link,long guidanceVersion) {}
  public record Payload(int schemaVersion,boolean sandbox,String orderId,UUID scopeId,long revision,
                        long reviewVersion,List<Work> work) {}
  public record Result(List<Condition> checks,Map<Field,List<String>> requests,List<String> changes,
                       List<String> locked,List<String> approvals,boolean waiverAllowed,
                       String token,UUID receipt,Payload payload,Simulation simulation) {}
  private record Source(long revision,JsonNode doc,boolean area,boolean current,boolean unavailable,
                        boolean clarification,UUID previous) {}

  private Source source(String order,UUID scope) {
    return db.query("""
        select c.revision,c.snapshot,ST_IsValid(s.area) and not ST_IsEmpty(s.area)
          and exists(select from order_monitoring_object_versions where revision_id=s.id),
          (c.snapshot->>'catalogVersion')::bigint=(select version from monitoring_object_settings where singleton)
          and (c.snapshot->>'serviceConfigVersion')::bigint=(select version from order_service_settings where singleton)
          and (c.snapshot->>'checklistConfigVersion')::bigint=(select coalesce(max(id),0)+1
             from service_checklist_object_rules where state<>'DRAFT'),
          exists(select from odms_review_feed where revision_id=s.id and issue_type='UNAVAILABLE'),
          exists(select from odms_review_feed where revision_id=s.id and status='OPEN'
             and issue_type not in ('UNAVAILABLE','CHECKLIST_ADVICE')),
          (select scope_revision_id from order_checklist_revisions where order_id=c.order_id
             and revision<c.revision and scope_revision_id is not null order by revision desc limit 1)
        from order_checklist_revisions c join order_scope_revisions s on s.id=c.scope_revision_id
        where c.order_id=? and s.id=? and c.draft_id is not null and current_database() like 'odms%copy%'
        """,(r,i)->new Source(r.getLong(1),JSON.readTree(r.getString(2)),r.getBoolean(3),r.getBoolean(4),
          r.getBoolean(5),r.getBoolean(6),r.getObject(7,UUID.class)),order,scope).stream().findFirst()
          .orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  private Map<String,JsonNode> facts(UUID scope) {
    var out=new HashMap<String,JsonNode>();
    db.query("select target_key,facts from odms_trial_item_inputs where scope_id=?",r->{
      out.put(r.getString(1),JSON.readTree(r.getString(2)));
    },scope);
    return out;
  }

  static final class Gate {
    final Map<Check,Set<String>> missing=new EnumMap<>(Check.class);
    final Map<Field,List<String>> requests=new EnumMap<>(Field.class);
    final List<String> approvals=new ArrayList<>(),changes=new ArrayList<>(),locked=new ArrayList<>();
    final List<Work> work=new ArrayList<>();
    void test(Check check,boolean ok,String key) {
      if(!ok) missing.computeIfAbsent(check,k->new LinkedHashSet<>()).add(key);
    }
    List<Condition> conditions() {
      return Arrays.stream(Check.values()).map(c->new Condition(c,!missing.containsKey(c),
          List.copyOf(missing.getOrDefault(c,Set.of())),switch(c) {
            case SURVEY,CONSENT,SERVICE,MANAGER -> "#trial";
            case AREA,VERSION -> "#scope";
            case SUPPLEMENT -> "#supplements";
            default -> "#review";
          })).toList();
    }
  }

  private void differences(Gate gate,String order,Source source,Review now) {
    if(source.previous()==null) return;
    var prior=reviews.get(order,source.previous()).getData();
    var before=source(order,source.previous()).doc();
    var opened=new HashMap<String,Set<Field>>();
    for(var t:prior.targets()) if(t.decision()!=null && "NEEDS_INFO".equals(t.decision().stage()))
      opened.put(t.key(),Set.copyOf(t.decision().responseFields()));
    var old=new HashMap<String,Target>();
    prior.targets().forEach(t->old.put(t.key(),t));
    for(var t:now.targets()) {
      var previous=old.remove(t.key());
      if(previous==null) changed(gate,opened,t.key(),Field.SCOPE);
      else {
        var fields=new TreeSet<String>();
        t.original().keySet().forEach(k->fields.add(k.toString()));
        previous.original().keySet().forEach(k->fields.add(k.toString()));
        for(var field:fields) if(!Objects.equals(previous.original().get(field),t.original().get(field)))
          changed(gate,opened,t.key(),switch(field) {
            case "images","videos","seconds","sources" -> Field.EVIDENCE;
            case "target","points","focusArea" -> Field.LOCATION;
            case "referenceIds" -> Field.REFERENCE;
            case "description","name","expectedResult","reason","purpose","notes" -> Field.GOAL;
            default -> Field.SCOPE;
          });
      }
    }
    old.keySet().stream().sorted().forEach(k->changed(gate,opened,k,Field.SCOPE));
    for(var field:List.of("area","objects","serviceApplications","pois","checklistPhotos"))
      if(!before.path(field).equals(source.doc().path(field))) {
        gate.changes.add(field);
        // Cross-target edits need a separate scope extension in Phase 5.
        if(!opened.isEmpty()) gate.locked.add(field);
      }
  }

  static void changed(Gate g,Map<String,Set<Field>> opened,String key,Field field) {
    String label=key+"/"+field;
    if(!g.changes.contains(label)) g.changes.add(label);
    var allowed=opened.getOrDefault(key,Set.of());
    if(!opened.isEmpty() && !allowed.contains(field) && !allowed.contains(Field.SCOPE)
        && !g.locked.contains(label)) g.locked.add(label);
  }

  static void evidence(Gate g,String key,JsonNode facts) {
    var groups=facts.path("groups");
    g.test(Check.MEDIA,!groups.isEmpty(),key);
    for(var group:groups) {
      var totals=group.path("totals");
      int images=totals.path("images").asInt(),videos=totals.path("videos").asInt();
      boolean valid=switch(group.path("selected").asText("")) {
        case "IMAGE" -> images>0 && videos==0;
        case "VIDEO" -> videos>0 && images==0;
        case "IMAGE_AND_VIDEO" -> images>0 && videos>0;
        default -> false;
      };
      g.test(Check.MEDIA,valid,key);
      g.test(Check.DURATION,videos==0 || totals.path("seconds").asInt()>0,key);
      for(String point:group.path("points").propertyNames()) {
        boolean present=false;
        for(var p:facts.path("points")) if(point.equals(p.asText())) present=true;
        g.test(Check.POI,present && images>=group.path("points").path(point).asInt(),key);
      }
    }
    g.test(Check.CRITERIA,!facts.path("sources").isEmpty(),key);
    for(var s:facts.path("sources")) g.test(Check.CRITERIA,!s.path("criteria").asText("").isBlank(),key);
  }

  public record EvidenceReview(Set<Check> blocked,List<Work> work) {}
  public static EvidenceReview inspect(Review review,Map<String,JsonNode> facts) {
    var g=new Gate();
    // A text-only offer cannot approve a separate checklist exception.
    evaluateFacts(g,review,facts,Set.of());
    if(review.trial()) g.test(Check.VERSION,false,"");
    return new EvidenceReview(Set.copyOf(g.missing.keySet()),List.copyOf(g.work));
  }
  static void evaluate(Gate g,Review review,Map<String,JsonNode> data,Simulation sim) {
    evaluateFacts(g,review,data,new HashSet<>(sim.consent()));
  }
  private static void evaluateFacts(Gate g,Review review,Map<String,JsonNode> data,Set<String> consent) {
    var index=new HashMap<String,Target>();
    review.targets().forEach(t->index.put(t.key(),t));
    for(var t:review.targets()) {
      var d=t.decision();
      String key=t.key();
      boolean item=key.startsWith("ITEM:");
      if(item) g.test(Check.VERSION,data.containsKey(key),key);
      boolean custom="CUSTOM".equals(t.risk());
      boolean advice="ADVICE".equals(t.risk()) || (t.original().get("adviceFields") instanceof List<?> f && !f.isEmpty());
      String stage=d==null?"PENDING":d.stage();
      boolean done=Set.of("ACCEPTED","CONFIRMED","REJECTED","ADVISED").contains(stage);
      if("NEEDS_INFO".equals(stage)) for(var field:d.responseFields())
        g.requests.computeIfAbsent(field,k->new ArrayList<>()).add(key);
      g.test(Check.SUPPLEMENT,!"NEEDS_INFO".equals(stage),key);
      if(custom) g.test(Check.CUSTOM,done,key);
      if(advice) g.test(Check.ADVICE,done && ("ANSWERED".equals(d.adviceStatus()) || "REJECTED".equals(stage)),key);
      if(item || "EXCEPTION".equals(t.risk())) g.test(Check.REQUIRED,done,key);
      if(!done) {
        if(d!=null && d.plan()!=null) g.test(Check.GUIDANCE,false,key);
        continue;
      }
      if("REJECTED".equals(stage) || "ADVISED".equals(stage) || !d.responseFields().isEmpty()
          || "EXCEPTION".equals(t.risk())) {
        if(!g.approvals.contains(key)) g.approvals.add(key);
        g.test(Check.CONSENT,consent.contains(key),key);
      }
      if("REJECTED".equals(stage) || "ADVISED".equals(stage)) continue;
      if(item && data.containsKey(key)) evidence(g,key,data.get(key));
      if(d.members().size()>1) {
        g.test(Check.DUPLICATES,d.members().stream().allMatch(k->index.containsKey(k)
            && Objects.equals(t.objectId(),index.get(k).objectId()) && index.get(k).decision()!=null
            && d.members().equals(index.get(k).decision().members())),key);
        if(!key.equals(d.members().getFirst())) continue;
      }
      if(!item && d.plan()==null) continue;
      var inputs=d.members().stream().map(k->data.get(k)).filter(Objects::nonNull).toList();
      if(inputs.isEmpty()) {
        JsonNode original=JSON.valueToTree(t.original());
        int images=original.path("images").asInt(),videos=original.path("videos").asInt();
        g.test(Check.MEDIA,images+videos>0,key);
        g.test(Check.DURATION,videos==0 || original.path("seconds").asInt()>0,key);
        var input=JSON.createObjectNode().put("images",images).put("videos",videos)
            .put("seconds",original.path("seconds").asInt());
        if(original.has("target")) input.set("target",original.path("target"));
        inputs=List.of(input);
      }
      if(d.plan()==null) g.work.add(new Work(key,t.objectId(),d.members(),inputs,null,null,0));
      else {
        g.test(Check.GUIDANCE,Objects.equals(d.guidanceConfirmedVersion(),d.guidanceVersion()),key);
        int n=0;
        for(var output:d.plan().outputs()) {
          g.test(Check.CRITERIA,!output.criteria().isBlank(),key);
          g.work.add(new Work(d.plan().kind()==Kind.SPLIT?key+"/"+(++n):key,t.objectId(),
              d.members(),inputs,output,d.plan().link(),d.guidanceVersion()));
        }
      }
    }
    g.test(Check.WORK,!g.work.isEmpty(),"");
    g.test(Check.DUPLICATES,g.work.stream().map(Work::key).distinct().count()==g.work.size(),"");
  }

  @PostMapping
  @Transactional
  public ApiResponse<Result> check(@PathVariable String order,@PathVariable UUID scope,@RequestBody Command command) {
    if (!order.startsWith("sandbox-") || !ChecklistTrialGuard.enabled(db))
      throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    db.queryForList("select id from orders where id=? for update",order);
    if(command.confirm()!=null) {
      db.execute("LOCK TABLE service_checklist_object_rules IN SHARE MODE");
      db.queryForList("select version from monitoring_object_settings where singleton for share");
      db.queryForList("select version from order_service_settings where singleton for share");
    }
    var s=source(order,scope);
    var review=reviews.get(order,scope).getData();
    if(review.version()!=command.version()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var sim=command.simulation();
    if(sim==null && command.confirm()==null) sim=db.query("""
        select simulation from order_checklist_trial_handoffs where scope_id=? and review_version=?
        """,(r,i)->JSON.readValue(r.getString(1),Simulation.class),scope,review.version()).stream().findFirst()
        .orElse(new Simulation(Survey.UNKNOWN,"",false,List.of()));
    if(sim==null || sim.consent()==null || sim.consent().size()>1000 || sim.survey()==null
        || sim.reason()==null || sim.reason().length()>1000) throw new ApiException(ErrorCode.INVALID_REQUEST);
    var g=new Gate();
    differences(g,order,s,review);
    var blocking=s.doc().path("preview").path("blocking");
    g.test(Check.AREA,s.area(),"");
    g.test(Check.VERSION,review.editable() && s.current() && review.trial(),"");
    g.test(Check.SERVICE,!s.unavailable() && (!s.clarification() || sim.serviceClarified())
        && !s.doc().path("serviceApplications").isEmpty(),"");
    g.test(Check.SUPPLEMENT,g.locked.isEmpty(),"");
    for(String change:g.changes) {
      if(Set.of("area","objects","pois","serviceApplications").contains(change) || change.endsWith("/GOAL")
          || change.endsWith("/LOCATION") || change.endsWith("/SCOPE")) {
        String key=change.split("/")[0];
        if(!g.approvals.contains(key)) g.approvals.add(key);
        g.test(Check.CONSENT,sim.consent().contains(key),key);
      }
    }
    g.test(Check.SURVEY,!sim.reason().isBlank() && (sim.survey()==Survey.VISITED ||
        waiver && sim.survey()==Survey.WAIVED),"");
    for(var issue:blocking) g.test(issue.asText().contains("POI")?Check.POI:Check.REQUIRED,false,issue.asText());
    evaluate(g,review,facts(scope),sim);
    if(!g.approvals.containsAll(sim.consent())) throw new ApiException(ErrorCode.INVALID_REQUEST);
    var payload=new Payload(1,true,order,scope,s.revision(),review.version(),g.work);
    var token=digest(List.of(actor.getCurrentUserId(),payload,sim));
    var saved=db.query("select id,fingerprint from order_checklist_trial_handoffs where scope_id=? and review_version=?",
        (r,i)->Map.entry(r.getObject(1,UUID.class),r.getString(2)),scope,review.version());
    UUID receipt=saved.isEmpty()?null:saved.getFirst().getKey();
    if(command.confirm()!=null) {
      if(!g.missing.isEmpty() || !token.equals(command.confirm()) ||
          receipt!=null && !token.equals(saved.getFirst().getValue())) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
      if(receipt==null) {
        receipt=UUID.randomUUID();
        db.update("""
            insert into order_checklist_trial_handoffs(id,order_id,revision,scope_id,review_version,actor_id,
              fingerprint,simulation,payload) values(?,?,?,?,?,?,?,?::jsonb,?::jsonb)
            """,receipt,order,s.revision(),scope,review.version(),actor.getCurrentUserId(),token,json(sim),json(payload));
      }
    }
    boolean confirmed=receipt!=null;
    String preview=g.missing.isEmpty() && receipt==null?token:null;
    g.test(Check.MANAGER,confirmed,"");
    return ApiResponse.ok(new Result(g.conditions(),g.requests,g.changes,g.locked,g.approvals,waiver,
        preview,receipt,payload,sim));
  }
}
