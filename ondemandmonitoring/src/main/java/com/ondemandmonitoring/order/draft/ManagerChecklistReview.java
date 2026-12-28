package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.domain.ChecklistGuidanceContent;
import com.ondemandmonitoring.order.enums.ChecklistReviewStatus;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnExpression("(${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false})"
    + " and ${odms.object-services.read-enabled:false} and ${odms.object-services.review-enabled:false}"
    + " and ${odms.object-checklists.enabled:false} and ${odms.object-checklists.review-enabled:false}")
@RequestMapping("/api/orders/{order}/scope-revisions/{scope}/checklist-review")
@PreAuthorize("hasRole('MANAGER') and @orderAuthorizationService.canViewOrder(#order)")
public class ManagerChecklistReview {
  private final JdbcTemplate db;
  private final AuthenticatedUserResolver user;

  public enum Action { ACCEPT, DRAFT, PROPOSE, CONFIRM, REQUEST_INFO, REJECT, ADVISE, REOPEN }
  public enum Kind { NORMALIZE, SPLIT, MERGE, LINK, CHANGE_SERVICE, REPLACE }
  public enum Field { GOAL, LOCATION, EVIDENCE, SERVICE, REFERENCE, SCOPE }
  public record Output(ChecklistGuidanceContent guidance,String criteria,String aiCriteria) {}
  public record Plan(Kind kind,List<Output> outputs,String link) {}
  public record Command(UUID operationId,Long version,List<String> keys,Action action,String reason,
                        String internalNote,List<Field> responseFields,Plan plan) {}
  public record Decision(String stage,ChecklistReviewStatus reviewStatus,String adviceStatus,long guidanceVersion,
                         Long guidanceConfirmedVersion,String reason,String internalNote,
                         List<Field> responseFields,Plan plan,List<String> members) {}
  public record Target(String key,UUID objectId,String objectName,String title,Map<?,?> original,
                       String risk,Decision decision) {}
  public record Option(UUID objectId,String link,String label) {}
  @org.springframework.beans.factory.annotation.Value("${odms.object-checklists.snapshot-sandbox:false}")
  private boolean sandbox;
  public record Review(long version,boolean editable,List<Target> targets,List<Option> options,boolean trial) {
    Review(long version,boolean editable,List<Target> targets,List<Option> options) {
      this(version,editable,targets,options,false);
    }
  }

  @GetMapping
  @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
  public ApiResponse<Review> get(@PathVariable String order,@PathVariable UUID scope) {
    return ApiResponse.ok(read(order,scope));
  }

  private Review read(String order,UUID scope) {
    var editable=db.query("""
        select coalesce(h.current_id=r.scope_revision_id and o.checklist_revision=r.revision
          and o.order_status in ('PENDING','UNDER_REVIEW'),false)
        from orders o join order_checklist_revisions r on r.order_id=o.id
        left join order_scope_heads h on h.order_id=o.id
        where o.id=? and o.checklist_model='OBJECT_BASED' and r.scope_revision_id=?
        """,(r,i)->r.getBoolean(1),order,scope);
    if(editable.isEmpty()) return new Review(0,false,List.of(),List.of());
    boolean canEdit=editable.getFirst();
    if(Boolean.TRUE.equals(db.queryForObject("select to_regclass('order_workflows') is not null",Boolean.class))){
      var workflow=db.queryForList("select manager_id,stage from order_workflows where order_id=?",order);
      if(!workflow.isEmpty()){
        var row=workflow.getFirst();
        if(row.get("manager_id")==null||!Objects.equals(row.get("manager_id"),user.getCurrentUserId()))
          throw new ApiException(ErrorCode.ACCESS_DENIED);
        canEdit &= Set.of("INITIAL_REVIEW","FEASIBILITY_REVIEW","SURVEY","SCOPE_PREPARATION").contains(row.get("stage"));
      }
    }
    var version=db.queryForObject("select coalesce(max(version),0) from order_checklist_review_events where scope_id=?",
        Long.class,scope);
    var targets=db.query("""
        select t.target_key,t.object_id,t.object_name,t.title,t.original,t.risk,d.decision
        from odms_checklist_review_targets t left join
          (select distinct on(target_key) target_key,decision from order_checklist_proposals
           where scope_id=? order by target_key,version desc) d using(target_key)
        where t.scope_id=? order by t.object_id,t.target_key
        """,(r,i)->new Target(r.getString(1),r.getObject(2,UUID.class),r.getString(3),r.getString(4),
            ScopeRepository.JSON.readValue(r.getString(5),Map.class),r.getString(6),
            r.getString(7)==null?null:ScopeRepository.JSON.readValue(r.getString(7),Decision.class)),scope,scope);
    var options=db.query("""
        select a.object_id,'CHANGE_SERVICE:'||a.application_id,
               coalesce(c.snapshot->'serviceNames'->>a.service_id::text,a.application->>'reason')
        from order_object_services a join order_checklist_revisions c on c.scope_revision_id=a.revision_id
        where a.revision_id=?
        union
        select a.object_id,'LINK:'||r.id,v.title_vi
        from order_object_services a join order_monitoring_object_versions o using(revision_id,object_id)
        join published_service_checklist_rules r on r.profile_id=a.service_id
        join checklist_definition_versions v on v.code=r.code and v.revision=r.revision
        where a.revision_id=? and v.stage='PROPOSED' and (r.type_code is null or r.type_code=o.item->>'typeCode')
        and coalesce(r.policy->>'library','')<>'INTERNAL_ONLY'
        order by 3
        """,(r,i)->new Option(r.getObject(1,UUID.class),r.getString(2),r.getString(3)),scope,scope);
    return new Review(version,canEdit,targets,options,
        sandbox && order.startsWith("sandbox-") && ChecklistTrialGuard.enabled(db));
  }

  private static void require(boolean ok) {
    if(!ok) throw new ApiException(ErrorCode.INVALID_REQUEST);
  }

  @PostMapping
  @Transactional
  public ApiResponse<Review> save(@PathVariable String order,@PathVariable UUID scope,@RequestBody Command c) {
    require(c.operationId()!=null && c.action()!=null && c.version()!=null && c.keys()!=null
        && !c.keys().isEmpty() && c.keys().size()<=50 && c.keys().stream().noneMatch(Objects::isNull)
        && new HashSet<>(c.keys()).size()==c.keys().size());
    var actor=user.getCurrentUserId();
    var hash=ScopeRepository.digest(List.of(actor,c));
    db.queryForList("select id from orders where id=? for update",order);
    var current=read(order,scope);
    var prior=db.queryForList("""
        select fingerprint from order_checklist_review_events where order_id=? and scope_id=? and operation_id=?
        """,String.class,order,scope,c.operationId());
    if(!prior.isEmpty() && hash.equals(prior.getFirst())) return ApiResponse.ok(current);
    if(!prior.isEmpty() || !current.editable() || current.version()!=c.version())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var rows=current.targets().stream().filter(t->c.keys().contains(t.key())).toList();
    require(rows.size()==c.keys().size());
    var decisions=decide(current,rows,c);
    long next=current.version()+1;
    db.update("""
        insert into order_checklist_review_events(order_id,revision,scope_id,version,operation_id,actor_id,fingerprint,action)
        select order_id,revision,scope_revision_id,?,?,?,?,? from order_checklist_revisions
        where order_id=? and scope_revision_id=?
        """,next,c.operationId(),actor,hash,c.action().name(),order,scope);
    db.batchUpdate("insert into order_checklist_proposals(scope_id,version,target_key,decision) values(?,?,?,?::jsonb)",
        decisions.entrySet().stream().map(e->new Object[]{scope,next,e.getKey(),ScopeRepository.json(e.getValue())}).toList());
    return ApiResponse.ok(read(order,scope));
  }

  private static String text(String s,int max,boolean required) {
    String value=s==null?"":s.strip();
    require(value.length()<=max && (!required || !value.isBlank()));
    return value;
  }

  private static Plan validate(Review current,Target target,Plan p,boolean draft) {
    require(p.kind()!=null && p.outputs()!=null && !p.outputs().isEmpty() && p.outputs().size()<=10);
    require((p.kind()==Kind.SPLIT)==(p.outputs().size()>1));
    if(p.kind()==Kind.LINK || p.kind()==Kind.CHANGE_SERVICE)
      require(p.link()!=null && p.link().startsWith(p.kind()+":") && current.options().stream()
          .anyMatch(o->o.objectId().equals(target.objectId()) && o.link().equals(p.link())));
    else require(p.link()==null);
    var outputs=p.outputs().stream().map(o->{
      require(o!=null);
      var guidance=ChecklistGuidanceContent.normalize(o.guidance());
      require(draft || ChecklistGuidanceContent.isComplete(guidance));
      return new Output(guidance,text(o.criteria(),2000,!draft),text(o.aiCriteria(),2000,false));
    }).toList();
    return new Plan(p.kind(),outputs,p.link());
  }

  static Map<String,Decision> decide(Review current,List<Target> rows,Command c) {
    var a=c.action();
    var first=rows.getFirst();
    var previous=first.decision();
    boolean writing=a==Action.DRAFT || a==Action.PROPOSE;
    boolean confirming=a==Action.CONFIRM;
    require(writing==(c.plan()!=null));
    if(confirming) require(previous!=null && "PROPOSED".equals(previous.stage()));
    var plan=writing?validate(current,first,c.plan(),a==Action.DRAFT):confirming?previous.plan():null;
    boolean merge=plan!=null && plan.kind()==Kind.MERGE;
    if(merge) require(rows.size()>1 && first.objectId()!=null && rows.stream()
        .allMatch(t->first.objectId().equals(t.objectId())));
    else if(a==Action.REOPEN) require(rows.size()>1 && rows.stream()
        .allMatch(t->t.decision()!=null && t.decision().members().size()>1));
    else if(rows.size()>1) require(a==Action.ACCEPT && rows.stream()
        .allMatch(t->"STANDARD".equals(t.risk()) && t.decision()==null));
    var fields=c.responseFields()==null?List.<Field>of():c.responseFields();
    require(fields.stream().noneMatch(Objects::isNull) && new HashSet<>(fields).size()==fields.size());
    if(a==Action.REQUEST_INFO) require(!fields.isEmpty());
    else if(a==Action.PROPOSE && plan.kind()!=Kind.NORMALIZE) require(fields.contains(Field.SCOPE));
    else if(!writing) require(fields.isEmpty());
    if(a==Action.REJECT) require(current.targets().stream().anyMatch(t->!c.keys().contains(t.key())
        && (t.key().startsWith("ITEM:") || "CUSTOM".equals(t.risk()))
        && (t.decision()==null || t.decision().reviewStatus()!=ChecklistReviewStatus.REJECTED)));
    var result=new LinkedHashMap<String,Decision>();
    for(var t:rows) {
      var old=t.decision();
      if(old!=null && old.members().size()>1)
        require(new HashSet<>(old.members()).equals(new HashSet<>(c.keys())));
      if(confirming) require(old!=null && "PROPOSED".equals(old.stage())
          && old.members().equals(previous.members()) && previous.plan().equals(old.plan()));
      boolean advice="ADVICE".equals(t.risk()) ||
          (t.original().get("adviceFields") instanceof List<?> requests && !requests.isEmpty());
      if(a==Action.ADVISE) require("ADVICE".equals(t.risk()));
      if(a==Action.ACCEPT) require(!advice && !"CUSTOM".equals(t.risk()));
      long version=old==null?0:old.guidanceVersion();
      if(merge) version=rows.stream().map(Target::decision).filter(Objects::nonNull)
          .mapToLong(Decision::guidanceVersion).max().orElse(0);
      String status=switch(a) {
        case ACCEPT -> "ACCEPTED"; case DRAFT -> "DRAFT"; case PROPOSE -> "PROPOSED";
        case CONFIRM -> "CONFIRMED"; case REQUEST_INFO -> "NEEDS_INFO";
        case REJECT -> "REJECTED"; case ADVISE -> "ADVISED";
        case REOPEN -> "REOPENED";
      };
      var reviewStatus=switch(a) {
        case ACCEPT -> ChecklistReviewStatus.INCLUDED;
        case REJECT -> ChecklistReviewStatus.REJECTED;
        case CONFIRM -> merge && !previous.members().getFirst().equals(t.key())
            ? ChecklistReviewStatus.DUPLICATE
            : t.key().startsWith("ITEM:") ? ChecklistReviewStatus.INCLUDED : ChecklistReviewStatus.ADDITIONAL;
        default -> ChecklistReviewStatus.PENDING;
      };
      result.put(t.key(),new Decision(status,reviewStatus,advice?(a==Action.ADVISE || confirming?"ANSWERED":
          a==Action.REJECT?"DECLINED":"REQUESTED"):null,
          writing?version+1:version,confirming?Long.valueOf(version):null,
          confirming?old.reason():text(c.reason(),2000,a!=Action.DRAFT && !(a==Action.ACCEPT && "STANDARD".equals(t.risk()))),
          confirming?old.internalNote():text(c.internalNote(),2000,false),confirming?old.responseFields():fields,
          plan,merge?(confirming?previous.members():c.keys()):List.of(t.key())));
    }
    return result;
  }
}
