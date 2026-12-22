package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.order.draft.ManagerChecklistReview.*;
import com.ondemandmonitoring.order.enums.ChecklistReviewStatus;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManagerChecklistReviewTest {
  private final UUID object=UUID.randomUUID();
  private final Target a=new Target("ITEM:a",object,"A","Front",Map.of(),"STANDARD",null);
  private final Target b=new Target("ITEM:b",object,"A","Rear",Map.of(),"STANDARD",null);
  private final Target custom=new Target("REQUEST:c",object,"A","Roof",
      Map.of("adviceFields",List.of("ANGLE")),"CUSTOM",null);

  private Decision decide(List<Target> rows, Action action,String reason,List<Field> fields) {
    var command=new Command(UUID.randomUUID(),0L,rows.stream().map(Target::key).toList(),
        action,reason,"",fields,null);
    return ManagerChecklistReview.decide(new Review(0,true,rows,List.of()),rows,command)
        .get(rows.getFirst().key());
  }

  @Test void standardBatchCannotIncludeCustomWork() {
    assertEquals(ChecklistReviewStatus.INCLUDED,decide(List.of(a,b),Action.ACCEPT,"",List.of()).reviewStatus());
    assertThrows(ApiException.class,()->decide(List.of(a,custom),Action.ACCEPT,"ok",List.of()));
    assertThrows(ApiException.class,()->decide(List.of(custom),Action.ACCEPT,"ok",List.of()));
    assertThrows(ApiException.class,()->decide(List.of(a),Action.REJECT,"no alternative",List.of()));
  }

  @Test void clarificationRequiresReasonAndFieldsAndPreservesAdvice() {
    assertThrows(ApiException.class,()->decide(List.of(custom),Action.REQUEST_INFO,"why",List.of()));
    assertThrows(ApiException.class,()->decide(List.of(custom),Action.REQUEST_INFO," ",List.of(Field.SCOPE)));
    var saved=decide(List.of(custom),Action.REQUEST_INFO,"which side",List.of(Field.LOCATION));
    assertEquals("REQUESTED",saved.adviceStatus());
    assertEquals(ChecklistReviewStatus.PENDING,saved.reviewStatus());
    assertEquals("NEEDS_INFO",saved.stage());
  }
}
