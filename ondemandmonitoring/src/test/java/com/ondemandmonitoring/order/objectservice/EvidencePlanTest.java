package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.EvidencePlan.*;
import static org.junit.jupiter.api.Assertions.*;
import com.ondemandmonitoring.order.objectservice.ChecklistRuleService.Range;
import java.util.*;
import org.junit.jupiter.api.Test;

class EvidencePlanTest {
  private final UUID p=UUID.randomUUID(),q=UUID.randomUUID();
  private Requirement photo(String key,int min,int max,int perPoint,boolean share,String... angles) {
    var group=new Group(key,Media.IMAGE,new Range(min,min,max),null,null,
        angles.length==0?Angle.FREE:Angle.REQUIRED,Set.of(angles),perPoint,share,false,0);
    return new Requirement(min,group,List.of(p,q));
  }
  @Test void sharedPointsAreSubsetsAndSeparatePointsAdd() {
    var shared=photo("MAIN",4,10,3,true);
    var separate=photo("MAIN",4,10,3,false);
    assertEquals(4,resolve(List.of(shared,shared),List.of()).totals().images());
    assertEquals(6,resolve(List.of(separate),List.of()).totals().images());
    assertEquals(8,resolve(List.of(shared,photo("DETAIL",4,10,0,false)),List.of()).totals().images());
  }
  @Test void anglesAndIncompatibleRanges() {
    var a=photo("MAIN",4,5,0,false,"LEFT","RIGHT");
    var b=photo("MAIN",6,7,0,false,"RIGHT","TOP");
    var sources=List.of(a,b);
    var edits=List.of(new Input("MAIN",null,8,null,null,Set.of("TOP","RIGHT")));
    var result=resolve(sources,edits);
    assertEquals(result,resolve(sources.reversed(),edits));
    var group=result.groups().getFirst();
    assertEquals(3,group.requiredAngles().size());
    assertTrue(group.issues().containsAll(List.of("IMAGES_CONFLICT","ANGLE_MISSING")));
  }
  @Test void chooseVideoAndEnforceMinimumSegment() {
    var g=new Group("MAIN",Media.IMAGE_OR_VIDEO,new Range(1,2,4),new Range(1,2,3),
        new Range(10,20,60),Angle.FREE,Set.of(),0,false,true,25);
    validate(List.of(g));
    var groups=List.of(new Requirement(2,g,List.of()));
    assertTrue(resolve(groups,List.of()).groups().getFirst().issues().contains("CHOOSE_MEDIA"));
    var clip=new Input("MAIN",Media.VIDEO,null,2,20,null);
    assertTrue(resolve(groups,List.of(clip)).groups().getFirst().issues().contains("SECONDS_RANGE"));
    assertEquals(new Totals(0,2,50),resolve(groups,List.of(new Input("MAIN",Media.VIDEO,null,null,null,null))).totals());
  }
  @Test void thresholdsAndBothMedia() {
    var g=new Group("MAIN",Media.IMAGE_AND_VIDEO,new Range(2,3,4),new Range(1,2,3),
        new Range(10,20,60),Angle.FREE,Set.of(),0,false,true,0);
    assertEquals(new Totals(3,2,40),resolve(List.of(new Requirement(1,g,List.of())),List.of()).totals());
    assertTrue(new Totals(501,51,3601).limits("ORDER").containsAll(List.of("IMAGES_LIMIT","VIDEOS_LIMIT","SECONDS_LIMIT")));
    assertTrue(new Totals(81,11,0).limits("OBJECT").containsAll(List.of("IMAGES_WARNING","VIDEOS_LIMIT")));
    assertThrows(RuntimeException.class,()->validate(List.of(g,g)));
  }
}
