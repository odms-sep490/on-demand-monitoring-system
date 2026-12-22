package com.ondemandmonitoring.order.draft;

import java.util.*;
import org.junit.jupiter.api.Test;
import static com.ondemandmonitoring.order.draft.ChecklistReadiness.*;
import static com.ondemandmonitoring.order.draft.ManagerChecklistReview.*;
import static org.junit.jupiter.api.Assertions.*;

class ChecklistReadinessTest {
  @Test void reopenedFieldsAreScopedToTheExactSource() {
    Gate g=new Gate();
    var opened=Map.of("a",Set.of(Field.LOCATION));
    changed(g,opened,"a",Field.LOCATION);
    changed(g,opened,"b",Field.LOCATION);
    changed(g,opened,"a",Field.EVIDENCE);
    assertEquals(List.of("b/LOCATION","a/EVIDENCE"),g.locked);
  }

  @Test void invalidMediaMissingPointAndDurationAreIndependent() {
    Gate g=new Gate();
    evidence(g,"a",ScopeRepository.JSON.readTree("""
        {"sources":[{"criteria":""}],"groups":[{"selected":"IMAGE_AND_VIDEO",
          "totals":{"images":0,"videos":1,"seconds":0},"points":{"p":1}}],"points":[]}
        """));
    assertEquals(Set.of(Check.POI,Check.MEDIA,Check.DURATION,Check.CRITERIA),g.missing.keySet());
  }

  @Test void missingExceptionAndPendingClarificationCannotBeAReadyOrder() {
    var t=new Target("EXCEPTION:1",UUID.randomUUID(),"Site","A",Map.of(),"EXCEPTION",null);
    var req=new Target("REQUEST:1",t.objectId(),"Site","B",Map.of(),"CUSTOM",null);
    var rows=List.of(t,req);
    var c=new ManagerChecklistReview.Command(UUID.randomUUID(),0L,List.of(req.key()),Action.REQUEST_INFO,
        "Which side?","internal",List.of(Field.LOCATION,Field.GOAL),null);
    var d=decide(new Review(0,true,rows,List.of()),List.of(req),c).get(req.key());
    var pending=new Target(req.key(),t.objectId(),"Site","B",Map.of(),"CUSTOM",d);
    Gate g=new Gate();
    evaluate(g,new Review(1,true,List.of(t,pending),List.of()),Map.of(),
        new Simulation(Survey.UNKNOWN,"",false,List.of()));
    assertEquals(Set.of(Check.REQUIRED,Check.CUSTOM,Check.SUPPLEMENT,Check.WORK),g.missing.keySet());
    assertEquals(List.of(req.key()),g.requests.get(Field.LOCATION));
    assertEquals(2,g.requests.size());
  }
}
