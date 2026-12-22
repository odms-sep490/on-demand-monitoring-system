package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.order.draft.OrderDraft.Body;
import com.ondemandmonitoring.order.draft.OrderDraft.Item;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import java.util.*;

/** One existing application may follow exactly one successor. Geometry lineage is
 * independently checked by DraftGeometry before a proposal can be persisted. */
final class ScopeAllocation {
  private ScopeAllocation() {}

  static boolean successor(Body old, Body next, UUID from, UUID to) {
    if (next.step()!=OrderDraft.Step.OBJECTS
        || next.objects().stream().anyMatch(i->i.id().equals(from))
        || old.objects().stream().anyMatch(i->i.id().equals(to))) return false;
    Item parent=old.objects().stream().filter(i->i.id().equals(from)).findFirst().orElse(null);
    Item target=next.objects().stream().filter(i->i.id().equals(to)).findFirst().orElse(null);
    if (parent==null || target==null) return false;
    return from.equals(target.splitFrom())
        || "WHOLE_AREA".equals(parent.typeCode()) != "WHOLE_AREA".equals(target.typeCode());
  }

  static boolean removed(Body old, Body next) {
    return old.objects().stream().anyMatch(i->next.objects().stream().noneMatch(n->n.id().equals(i.id())));
  }

  static boolean validMove(Body old, Body next, Application prior, Application proposed) {
    if (prior==null) return false;
    if (prior.objectId().equals(proposed.objectId())) return prior.equals(proposed);
    if (!successor(old,next,prior.objectId(),proposed.objectId())) return false;
    // Reassignment cannot simultaneously replace files, duplicate points or change quantities.
    return proposed.equals(new Application(prior.applicationId(),proposed.objectId(),prior.sourceType(),
        prior.serviceId(),prior.customRequestId(),"",prior.purpose(),prior.focusArea(),prior.expectedResult(),
        prior.notes(),prior.outputIds(),prior.checklistAdvice(),prior.outputAdvice(),prior.focusPoints(),
        prior.referenceIds()));
  }

  static boolean sameSelection(Application a, Application b) {
    return Objects.equals(a.serviceId(),b.serviceId())
        && Objects.equals(a.customRequestId(),b.customRequestId());
  }
}
