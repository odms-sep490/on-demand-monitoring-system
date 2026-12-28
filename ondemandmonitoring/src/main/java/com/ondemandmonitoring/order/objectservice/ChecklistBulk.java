package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.OrderDraft;
import com.ondemandmonitoring.order.objectservice.ChecklistContract.Selection;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview.*;
import com.ondemandmonitoring.order.objectservice.EvidencePlan.Input;
import jakarta.validation.constraints.*;
import java.util.*;

/** IDs, permissions and values are resolved from the owner's saved draft, never from client snapshots. */
public final class ChecklistBulk {
  private ChecklistBulk() {}
  public enum Field { SELECTION, EVIDENCE, NOTES }
  public enum Status { CHANGED, UNCHANGED, PROTECTED, OUT_OF_SCOPE, INCOMPATIBLE }
  public record Spec(@NotBlank @Size(max=20) String code, UUID sourceId,
      @NotEmpty @Size(max=100) List<@NotNull UUID> targets,
      @NotEmpty @Size(max=3) Set<@NotNull Field> fields, Selection selection,
      @Size(max=80) String typeCode, UUID serviceId, Boolean selected, boolean overwrite) {}
  public record Line(UUID applicationId,Status status) {}
  public record Plan(List<Choice> choices,List<Line> lines) {
    public boolean applicable() {
      return !lines.isEmpty() && lines.stream().allMatch(l->l.status()==Status.CHANGED);
    }
  }

  private static void require(boolean ok) {
    if(!ok) throw new ApiException(ErrorCode.INVALID_REQUEST,"Phạm vi thao tác checklist không hợp lệ.");
  }

  public static Plan plan(ChecklistPreview engine,OrderDraft.Body body,List<Choice> saved,
                          List<ChecklistPois.Poi> pois,Set<UUID> suspended,Spec spec) {
    return plan(new ChecklistPreview.Catalog(engine.published(body)),body,saved,pois,suspended,spec);
  }

  public static Plan plan(ChecklistPreview.Catalog catalog,OrderDraft.Body body,List<Choice> saved,
                          List<ChecklistPois.Poi> pois,Set<UUID> suspended,Spec spec) {
    require(spec.targets().size()==new HashSet<>(spec.targets()).size());
    require(spec.sourceId()==null ? spec.selection()!=null && spec.fields().equals(Set.of(Field.SELECTION))
        : spec.selection()==null && !spec.targets().contains(spec.sourceId()));
    var rules=catalog.rules.stream().filter(r->r.code().equals(spec.code())).toList();
    var edits=new LinkedHashMap<UUID,Choice>();
    var other=new ArrayList<Choice>();
    for(var c:saved) {
      if(c.code().equals(spec.code())) edits.put(c.applicationId(),c);
      else other.add(c);
    }
    var current=ChecklistPreview.calculate(body,rules,List.copyOf(edits.values()),pois);
    var groups=new HashMap<UUID,Task>();
    var sources=new HashMap<UUID,Source>();
    for(var task:current.tasks()) for(var s:task.sources()) {
      groups.put(s.applicationId(),task);
      sources.put(s.applicationId(),s);
    }
    var source=sources.get(spec.sourceId());
    require(spec.sourceId()==null || source!=null && !suspended.contains(spec.sourceId()));
    var fields=spec.fields();
    var copy=fields.contains(Field.EVIDENCE)?evidence(groups.get(spec.sourceId()),edits):null;
    require(!fields.contains(Field.EVIDENCE) || copy!=null);
    require(!fields.contains(Field.NOTES) || source.notes()!=null && !source.notes().isBlank());
    var selection=source==null?spec.selection():source.intent();
    var lines=new LinkedHashMap<UUID,Status>();
    var original=Map.copyOf(edits);
    for(UUID id:spec.targets()) {
      var task=groups.get(id);
      var target=sources.get(id);
      if(task==null || suspended.contains(id)
          || spec.selected()!=null && spec.selected()!=target.selected()
          || spec.serviceId()!=null && !spec.serviceId().equals(target.serviceId())
          || spec.typeCode()!=null && body.objects().stream().noneMatch(o->o.id().equals(task.objectId()) && o.typeCode().equals(spec.typeCode()))) {
        lines.put(id,Status.OUT_OF_SCOPE);
        continue;
      }
      var old=edits.get(id);
      var intent=fields.contains(Field.SELECTION)?selection:target.intent();
      var notes=fields.contains(Field.NOTES)?source.notes():target.notes();
      var previous=old==null?null:old.evidence();
      if(copy!=null && (task==groups.get(spec.sourceId()) || task.sources().stream()
          .anyMatch(s->!spec.targets().contains(s.applicationId())))) {
        // Evidence belongs to the merged task. Require every affected source in the confirmation.
        lines.put(id,Status.INCOMPATIBLE);
        continue;
      }
      var owner=task.sources().stream().map(Source::applicationId).filter(key->hasEvidence(original.get(key)))
          .findFirst().orElse(task.sources().getFirst().applicationId());
      var existing=original.get(owner);
      boolean evidenceChange=copy!=null && (!hasEvidence(existing) || !copy.equals(existing.evidence()));
      var next=new Choice(id,spec.code(),intent,target.splitReason(),copy!=null && owner.equals(id)?copy:previous,target.exceptionReason(),notes);
      boolean same=next.equals(old) || old==null && intent==Selection.DEFAULT && notes==null && next.evidence()==null;
      if(same && !evidenceChange) {
        lines.put(id,Status.UNCHANGED);
      } else if(!spec.overwrite() && (intent!=target.intent() && target.intent()!=Selection.DEFAULT
          || !Objects.equals(notes,target.notes()) && target.notes()!=null
          || evidenceChange && hasEvidence(existing))) {
        lines.put(id,Status.PROTECTED);
      } else {
        lines.put(id,Status.CHANGED);
        if(!same) edits.put(id,next);
      }
    }
    // Re-evaluate each affected merged task with its own requirements and POIs, using one rules query.
    for(var task:current.tasks()) {
      var ids=task.sources().stream().map(Source::applicationId).toList();
      if(ids.stream().noneMatch(id->lines.get(id)==Status.CHANGED)) continue;
      var slice=new OrderDraft.Body(body.step(),body.catalogVersion(),body.area(),body.objects(),body.reasons(),
          body.schemaVersion(),body.serviceConfigVersion(),body.serviceApplications().stream()
              .filter(a->ids.contains(a.applicationId())).toList(),body.customServiceRequests(),body.pairReasons());
      try {
        var result=ChecklistPreview.calculate(slice,rules,ids.stream().map(edits::get).filter(Objects::nonNull).toList(),pois);
        var resolved=result.tasks().getFirst().evidence();
        require(result.blocking().stream().allMatch("UNCOVERED"::equals));
        require(copy==null || copy.stream().allMatch(e->resolved.groups().stream().anyMatch(g->g.key().equals(e.key()))));
      } catch(ApiException conflict) {
        for(var id:ids) if(lines.get(id)==Status.CHANGED) {
          lines.put(id,Status.INCOMPATIBLE);
          edits.remove(id);
          if(original.containsKey(id)) edits.put(id,original.get(id));
        }
      }
    }
    other.addAll(edits.values());
    require(other.size()<=500);
    return new Plan(List.copyOf(other),lines.entrySet().stream().map(e->new Line(e.getKey(),e.getValue())).toList());
  }

  private static boolean hasEvidence(Choice c) {
    return c!=null && c.evidence()!=null && !c.evidence().isEmpty();
  }

  private static List<Input> evidence(Task task,Map<UUID,Choice> edits) {
    return task.sources().stream().map(s->edits.get(s.applicationId())).filter(ChecklistBulk::hasEvidence)
        .map(Choice::evidence).findFirst().orElse(null);
  }
}
