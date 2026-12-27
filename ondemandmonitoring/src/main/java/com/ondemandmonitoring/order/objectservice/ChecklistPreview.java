package com.ondemandmonitoring.order.objectservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.objectservice.ChecklistContract.Selection;
import com.ondemandmonitoring.order.objectservice.EvidencePlan.Input;
import com.ondemandmonitoring.order.objectservice.ChecklistRuleService.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only calculation against one saved scope and one snapshot of published rules. */
@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    name="odms.object-checklists.enabled",havingValue="true")
@RequiredArgsConstructor
public class ChecklistPreview {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final NamedParameterJdbcTemplate jdbc;

  // Only immutable, published configuration is shared. Never cache a draft or calculated result.
  private record Key(long revision,long events,List<UUID> profiles) {}
  private record Cached(long loadedAt,Catalog value) {}
  private final Map<Key,Cached> cache=new LinkedHashMap<>(32,.75f,true);
  private static final long TTL=java.time.Duration.ofMinutes(10).toNanos();

  public static final class Catalog {
    final List<Rule> rules;
    Catalog(List<Rule> rules) { this.rules=List.copyOf(rules); }
    public Result load(OrderDraft.Body body,List<Choice> choices,List<ChecklistPois.Poi> pois) {
      return calculate(body,rules,choices,pois);
    }
    public Result load(OrderDraft.Body body,List<Choice> choices,List<ChecklistPois.Poi> pois,Set<Origin> overrides) {
      return calculate(body,rules,choices,pois,overrides,false);
    }
    public Result load(OrderDraft.Body body,List<Choice> choices,List<ChecklistPois.Poi> pois,Set<Origin> overrides,boolean allowFreeEdit) {
      return calculate(body,rules,choices,pois,overrides,allowFreeEdit);
    }
    public Result baseline(OrderDraft.Body body) {
      return calculate(body,rules,List.of());
    }
  }

  /** The caller reads the version in the same repeatable-read preview transaction.
   * Saves, refreshes and snapshot publication always read through to the database. */
  public Catalog catalog(OrderDraft.Body body,long revision,long events,boolean fresh) {
    if(fresh) return new Catalog(published(body));
    var key=new Key(revision,events,body.serviceApplications().stream().map(Application::serviceId)
        .filter(Objects::nonNull).distinct().sorted().toList());
    long now=System.nanoTime();
    synchronized(cache) {
      var hit=cache.get(key);
      if(hit!=null && now-hit.loadedAt()<TTL) return hit.value();
    }
    var value=new Catalog(published(body));
    synchronized(cache) {
      cache.put(key,new Cached(now,value));
      if(cache.size()>32) cache.remove(cache.keySet().iterator().next());
    }
    return value;
  }

  public record Choice(@NotNull UUID applicationId, @NotBlank @Size(max=20) String code,
                       @NotNull Selection intent, @Size(max=500) String splitReason,
                       @Size(max=10) List<@NotNull @Valid Input> evidence,
                       @Size(max=500) String exceptionReason,@Size(max=1000) String notes) {
    public Choice(UUID applicationId,String code,Selection intent,String splitReason,List<Input> evidence) {
      this(applicationId,code,intent,splitReason,evidence,null,null);
    }
    public Choice(UUID applicationId,String code,Selection intent,String splitReason) {
      this(applicationId,code,intent,splitReason,null);
    }
  }
  public record Request(@Positive long version, @NotNull @Size(max=500) List<@NotNull @Valid Choice> choices,
      @Size(max=60) List<ChecklistRequests.@NotNull @Valid Request> requests) {
    public Request(long version,List<Choice> choices) { this(version,choices,null); }
  }
  record Rule(long id, UUID profile, String type, String code, int revision, String titleVi,
              String titleEn, String media, Policy policy,
              String acceptanceVi, String acceptanceEn, String imageCriterionVi) {
    Rule(long id, UUID profile, String type, String code, int revision, String titleVi,
         String titleEn, String media, Policy policy) {
      this(id, profile, type, code, revision, titleVi, titleEn, media, policy, null, null, null);
    }
  }
  public record Source(UUID applicationId,UUID serviceId,long ruleId,Outcome outcome,boolean conditional,
                       Selection intent,boolean selected,String splitReason,Library library,
                       boolean allowException,String exceptionReason,String notes) {}
  public record Task(UUID objectId,String code,int revision,String titleVi,String titleEn,
                     String media,List<Source> sources,boolean similar,EvidencePlan.Plan evidence,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                     String descriptionVi,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                     String descriptionEn,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                     String acceptanceVi,
                     @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                     String acceptanceEn) {
    public Task(UUID objectId,String code,int revision,String titleVi,String titleEn,
                String media,List<Source> sources,boolean similar,EvidencePlan.Plan evidence) {
      this(objectId,code,revision,titleVi,titleEn,media,sources,similar,evidence,null,null,null,null);
    }
  }
  public record Summary(EvidencePlan.Totals totals,List<String> issues) {}
  public record Result(List<Task> tasks,List<UUID> uncovered,List<UUID> advice) {
    @com.fasterxml.jackson.annotation.JsonProperty("blocking")
    public Set<String> blocking() {
      var issues=new TreeSet<String>();
      if(!uncovered.isEmpty()) issues.add("UNCOVERED");
      issues.addAll(order().issues());
      objects().values().forEach(o->issues.addAll(o.issues()));
      var selected=tasks.stream().filter(t->t.sources().stream().anyMatch(Source::selected)).toList();
      if(selected.size()>ChecklistContract.LIMITS.itemsPerOrder().max() ||
          selected.stream().collect(java.util.stream.Collectors.groupingBy(Task::objectId,
              java.util.stream.Collectors.counting())).values().stream().anyMatch(n->n>ChecklistContract.LIMITS.itemsPerObject().max()))
        issues.add("TASK_LIMIT");
      for(var t:selected) {
        issues.addAll(t.evidence().issues());
        t.evidence().groups().forEach(g->issues.addAll(g.issues()));
      }
      issues.removeIf(s->s.endsWith("_WARNING"));
      return issues;
    }
    @com.fasterxml.jackson.annotation.JsonProperty("warnings")
    public Set<String> warnings() {
      var warnings=new TreeSet<>(order().issues());
      objects().values().forEach(o->warnings.addAll(o.issues()));
      tasks.forEach(t->warnings.addAll(t.evidence().issues()));
      warnings.removeIf(s->!s.endsWith("_WARNING"));
      return warnings;
    }
    @com.fasterxml.jackson.annotation.JsonProperty("objects")
    public Map<UUID,Summary> objects() {
      Map<UUID,EvidencePlan.Totals> map=new TreeMap<>();
      for(var task:tasks) map.merge(task.objectId(),task.evidence().totals(),EvidencePlan.Totals::plus);
      Map<UUID,Summary> result=new TreeMap<>();
      map.forEach((k,t)->result.put(k,new Summary(t,t.limits("OBJECT"))));
      return result;
    }
    @com.fasterxml.jackson.annotation.JsonProperty("order")
    public Summary order() {
      var total=tasks.stream().map(t->t.evidence().totals()).reduce(EvidencePlan.Totals.ZERO,EvidencePlan.Totals::plus);
      return new Summary(total,total.limits("ORDER"));
    }
  }
  public record Origin(UUID application,String code) {}
  private record Scope(UUID object,String code,int revision,String purpose,String focus,String result,
                       String notes,List<?> points,Set<UUID> files,Set<UUID> outputs,UUID separate) {}

  public Result load(OrderDraft.Body body,List<Choice> choices) {
    return load(body,choices,ChecklistPois.legacy(body.serviceApplications()));
  }

  public Result load(OrderDraft.Body body,List<Choice> choices,List<ChecklistPois.Poi> pois) {
    return calculate(body,published(body),choices,pois);
  }

  List<Rule> published(OrderDraft.Body body) {
    var ids = body.serviceApplications().stream().map(Application::serviceId).filter(Objects::nonNull).distinct().toList();
    return published(ids);
  }

  private List<Rule> published(Collection<UUID> ids) {
    List<Rule> rules = ids.isEmpty()?List.of():jdbc.query("""
        SELECT r.id,r.profile_id,r.type_code,r.code,r.revision,v.title_vi,v.title_en,v.media_type,r.policy,
               v.acceptance_vi,v.acceptance_en,v.image_criterion_vi
        FROM published_service_checklist_rules r JOIN checklist_definition_versions v USING(code,revision)
        WHERE r.profile_id IN (:ids) AND v.stage='PROPOSED'
        ORDER BY r.profile_id,r.code,r.type_code
        """, Map.of("ids",ids), (r,i)->{
          try {
            return new Rule(r.getLong(1),r.getObject(2,UUID.class),r.getString(3),r.getString(4),
                r.getInt(5),r.getString(6),r.getString(7),r.getString(8),JSON.readValue(r.getString(9),Policy.class),
                r.getString(10),r.getString(11),r.getString(12));
          } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Invalid published checklist rule",ex);
          }
        });
    return rules;
  }

  private static void require(boolean valid) {
    if (!valid) throw new ApiException(ErrorCode.INVALID_REQUEST,"Lựa chọn checklist không hợp lệ.");
  }

  public record Description(String code,String titleVi,String titleEn,String media,Outcome outcome) {}
  private record Match(Rule rule,Outcome outcome) {}

  // Resolve the same published rules for the drawer before any application exists.
  public Map<UUID,Map<UUID,List<Description>>> descriptions(List<OrderDraft.Item> items,
      Map<String,List<UUID>> visible) {
    var ids=visible.values().stream().flatMap(Collection::stream).distinct().toList();
    var rules=published(ids).stream().collect(java.util.stream.Collectors.groupingBy(Rule::profile));
    Map<UUID,Map<UUID,List<Description>>> result=new HashMap<>();
    for (var item:items) {
      for (var profile:visible.getOrDefault(item.typeCode(),List.of())) {
        var matches=applicable(item,profile,rules.getOrDefault(profile,List.of()));
        result.computeIfAbsent(profile,key->new HashMap<>()).put(item.id(),matches.stream()
            .map(m->new Description(m.rule().code(),m.rule().titleVi(),m.rule().titleEn(),
                m.rule().media(),m.outcome())).toList());
      }
    }
    return result;
  }

  private static List<Match> applicable(OrderDraft.Item item,UUID profile,List<Rule> rules) {
    List<Match> result=new ArrayList<>();
    Map<String,Rule> effective=new TreeMap<>();
    for (var r:rules) {
      if (!profile.equals(r.profile())) continue;
      if (item.typeCode().equals(r.type())) effective.put(r.code(),r);
      else if (r.type()==null) effective.putIfAbsent(r.code(),r);
    }
    for (var r:effective.values()) {
      if(r.policy().library()==Library.INTERNAL_ONLY) continue;
      var condition=r.policy().condition();
      var answer=condition==null?null:item.answers().get(condition.field());
      var outcome=r.policy().evaluate(answer==null||answer.unknown()?null:JSON.valueToTree(answer.value()));
      if (outcome!=Outcome.NOT_APPLICABLE) result.add(new Match(r,outcome));
    }
    return result;
  }

  static Result calculate(OrderDraft.Body body,List<Rule> rules,List<Choice> choices) {
    return calculate(body,rules,choices,ChecklistPois.legacy(body.serviceApplications()));
  }

  static Result calculate(OrderDraft.Body body,List<Rule> rules,List<Choice> choices,List<ChecklistPois.Poi> pois) {
    return calculate(body,rules,choices,pois,Set.of());
  }

  static Result calculate(OrderDraft.Body body,List<Rule> rules,List<Choice> choices,List<ChecklistPois.Poi> pois,Set<Origin> overrides) {
    return calculate(body,rules,choices,pois,overrides,false);
  }

  static Result calculate(OrderDraft.Body body,List<Rule> rules,List<Choice> choices,List<ChecklistPois.Poi> pois,Set<Origin> overrides,boolean allowFreeEdit) {
    Map<Origin,Choice> pending = new HashMap<>();
    for (var c:choices) {
      require(c.splitReason()==null || !c.splitReason().isBlank());
      require(pending.put(new Origin(c.applicationId(),c.code()),c)==null);
    }
    Map<Scope,List<Source>> groups = new LinkedHashMap<>();
    Map<Scope,Rule> definitions = new HashMap<>();
    Map<Scope,List<EvidencePlan.Requirement>> requirements=new HashMap<>();
    Map<Scope,List<EvidencePlan.Input>> edits=new HashMap<>();
    Map<Scope,Set<String>> knownKeys=new HashMap<>();
    var uncovered = new TreeSet<UUID>();
    var advice = new TreeSet<UUID>();
    int sourceCount=0;
    for (var app:body.serviceApplications().stream().sorted(Comparator.comparing(Application::objectId)
        .thenComparing(Application::applicationId)).toList()) {
      var item = body.objects().stream().filter(o->o.id().equals(app.objectId())).findFirst().orElseThrow();
      UUID id=app.applicationId();
      if (app.checklistAdvice() || app.serviceId()==null) advice.add(id);
      if (app.serviceId()==null) continue;
      uncovered.add(id);
      for (var match:applicable(item,app.serviceId(),rules)) {
        var r=match.rule();
        var condition=r.policy().condition();
        var outcome=match.outcome();
        var effectiveOutcome=allowFreeEdit?Outcome.RECOMMENDED:outcome;
        var effectiveLibrary=allowFreeEdit?Library.SERVICE_ONLY:r.policy().library();
        require(++sourceCount<=ChecklistContract.LIMITS.sourcesPerOrder().max());
        var choice=pending.remove(new Origin(id,r.code()));
        Selection intent=choice==null?Selection.DEFAULT:choice.intent();
        String split=choice==null?null:choice.splitReason();
        if (!allowFreeEdit && effectiveOutcome==Outcome.CONSULT) {
          advice.add(id);
          require(intent==Selection.DEFAULT);
        }
        boolean overridden = overrides != null && overrides.contains(new Origin(id, r.code()));
        require(allowFreeEdit || overridden || outcome!=Outcome.REQUIRED || intent!=Selection.DESELECTED);
        String reason=choice==null?null:choice.exceptionReason();
        boolean allowed=!allowFreeEdit && effectiveOutcome==Outcome.REQUIRED && r.policy().allowException();
        require(reason==null || allowed && !reason.isBlank());
        if(!allowFreeEdit && (reason!=null || (effectiveLibrary==Library.REVIEW_REQUIRED && intent==Selection.SELECTED)))
          advice.add(id);
        boolean selected=intent==Selection.SELECTED || intent==Selection.DEFAULT
            && (effectiveOutcome==Outcome.REQUIRED || effectiveOutcome==Outcome.RECOMMENDED);
        if (selected) uncovered.remove(id);
        var bindings=ChecklistPois.bindings(pois,id,r.code());
        var scope=new Scope(item.id(),r.code(),r.revision(),app.purpose(),app.focusArea(),app.expectedResult(),
            app.notes(),bindings,Set.copyOf(app.referenceIds()),Set.copyOf(app.outputIds()),
            split!=null || (!allowFreeEdit && effectiveOutcome==Outcome.CONSULT)?id:null);
        definitions.put(scope,r);
        var evidenceGroups=EvidencePlan.groups(r.policy(),r.media());
        var available=knownKeys.computeIfAbsent(scope,k->new HashSet<>());
        evidenceGroups.forEach(g->available.add(g.key()));
        if(selected) {
          var points=bindings.stream().filter(b->b.role()!=ChecklistContract.Role.REFERENCE)
              .map(ChecklistPois.Binding::id).toList();
          boolean separate=bindings.stream().anyMatch(b->b.sharing()==ChecklistPois.Sharing.SEPARATE);
          for(var g:evidenceGroups)
            requirements.computeIfAbsent(scope,k->new ArrayList<>()).add(new EvidencePlan.Requirement(r.id(),g,points,separate));
        }
        if(choice!=null && choice.evidence()!=null && !choice.evidence().isEmpty())
          require(edits.put(scope,choice.evidence())==null);
        groups.computeIfAbsent(scope,k->new ArrayList<>()).add(new Source(id,app.serviceId(),r.id(),
            effectiveOutcome,condition!=null,intent,selected,split,effectiveLibrary,allowed,reason,
            choice==null?null:choice.notes()));
      }
    }
    require(pending.isEmpty());
    uncovered.removeAll(advice);
    var tasks=new ArrayList<Task>();
    for (var entry:groups.entrySet()) {
      var scope=entry.getKey();
      var rule=definitions.get(scope);
      boolean similar=definitions.entrySet().stream().anyMatch(e->!e.getKey().equals(scope)
          && e.getKey().object().equals(scope.object()) && (e.getKey().code().equals(scope.code())
          || ChecklistRuleService.similar(rule.titleVi(),e.getValue().titleVi())));
      var active=requirements.getOrDefault(scope,List.of());
      var keys=active.stream().map(x->x.group().key()).collect(java.util.stream.Collectors.toSet());
      var requested=edits.getOrDefault(scope,List.of());
      var seen=new HashSet<String>();
      for(var edit:requested)
        require(edit!=null && knownKeys.get(scope).contains(edit.key()) && seen.add(edit.key()));
      var retained=requested.stream().filter(e->keys.contains(e.key())).toList();
      String descriptionVi = rule.imageCriterionVi() != null && !rule.imageCriterionVi().isBlank()
          ? rule.imageCriterionVi() : rule.acceptanceVi();
      tasks.add(new Task(scope.object(),rule.code(),rule.revision(),rule.titleVi(),rule.titleEn(),
          rule.media(),List.copyOf(entry.getValue()),similar,
          EvidencePlan.resolve(active,retained),descriptionVi,rule.acceptanceEn(),rule.acceptanceVi(),rule.acceptanceEn()));
    }
    return new Result(tasks,List.copyOf(uncovered),List.copyOf(advice));
  }
}
