package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistContract.Selection.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistPreview.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistRuleService.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.common.exception.ApiException;
import java.util.*;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Target;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Level;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Kind;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Field;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Request;
import org.junit.jupiter.api.Test;

class ChecklistPreviewTest {
  @Test void bulkProtectsOverridesAndRejectsMandatoryRemovalAndForeignTargets() {
    var engine=org.mockito.Mockito.mock(ChecklistPreview.class);
    var draft=body(a,b,c);
    org.mockito.Mockito.when(engine.published(draft)).thenReturn(rules);
    var old=List.of(new Choice(b.applicationId(),"GEN01",SELECTED,null));
    var spec=new ChecklistBulk.Spec("GEN01",null,List.of(a.applicationId(),b.applicationId(),c.applicationId()),
        Set.of(ChecklistBulk.Field.SELECTION),DESELECTED,"BUILDING",null,true,false);
    var plan=ChecklistBulk.plan(engine,draft,old,List.of(),Set.of(c.applicationId()),spec);
    assertFalse(plan.applicable());
    assertEquals(old,plan.choices());
    assertEquals(List.of(ChecklistBulk.Status.INCOMPATIBLE,ChecklistBulk.Status.PROTECTED,ChecklistBulk.Status.OUT_OF_SCOPE),
        plan.lines().stream().map(ChecklistBulk.Line::status).toList());
    var overwrite=new ChecklistBulk.Spec("GEN01",null,List.of(b.applicationId()),spec.fields(),DESELECTED,
        "BUILDING",second,true,true);
    assertTrue(ChecklistBulk.plan(engine,draft,old,List.of(),Set.of(),overwrite).applicable());
    var wrongService=new ChecklistBulk.Spec("GEN01",null,List.of(b.applicationId()),spec.fields(),DESELECTED,
        "BUILDING",first,true,true);
    assertFalse(ChecklistBulk.plan(engine,draft,old,List.of(),Set.of(),wrongService).applicable());
  }

  @Test void bulkRequiresAllMergedSourcesForSharedEvidenceAndKeepsOneOwner() {
    var engine=org.mockito.Mockito.mock(ChecklistPreview.class);
    var draft=body(a,b,c);
    org.mockito.Mockito.when(engine.published(draft)).thenReturn(rules);
    var saved=List.of(new Choice(c.applicationId(),"GEN01",DEFAULT,null,
        List.of(new EvidencePlan.Input("MAIN",null,3,null,null,null))));
    java.util.function.Function<List<UUID>,ChecklistBulk.Plan> copy=targets->ChecklistBulk.plan(
        engine,draft,saved,List.of(),Set.of(),new ChecklistBulk.Spec("GEN01",c.applicationId(),targets,
            Set.of(ChecklistBulk.Field.EVIDENCE),null,null,null,null,false));
    assertFalse(copy.apply(List.of(a.applicationId())).applicable());
    var all=copy.apply(List.of(b.applicationId(),a.applicationId()));
    assertTrue(all.applicable());
    assertEquals(2,all.choices().size());
    assertEquals(6,calculate(draft,rules,all.choices()).order().totals().images());
    assertThrows(ApiException.class,()->copy.apply(List.of(a.applicationId(),a.applicationId())));
  }

  @Test void separateEvidenceDoesNotMergeAcrossServices() {
    var left=new ChecklistPois.Link(a.applicationId(),null,ChecklistContract.Role.REQUIRED,ChecklistPois.Sharing.SHARED);
    var right=new ChecklistPois.Link(b.applicationId(),"GEN01",left.role(),left.sharing());
    var poi=new ChecklistPois.Poi(UUID.randomUUID(),alpha,ChecklistPois.Kind.RELATIVE,List.of(),
        "North wall","2","N",List.of(left,right));
    assertEquals(1,calculate(body(a,b),rules,List.of(),List.of(poi)).tasks().size());
    var isolated=new ChecklistPois.Link(right.applicationId(),right.code(),right.role(),ChecklistPois.Sharing.SEPARATE);
    var split=new ChecklistPois.Poi(poi.id(),alpha,poi.kind(),poi.vertices(),poi.description(),poi.floor(),
        poi.direction(),List.of(left,isolated));
    assertEquals(2,calculate(body(a,b),rules,List.of(),List.of(split)).tasks().size());
  }
  @Test void requestOriginalIsSharedAndAdviceIsScoped() {
    var draft=body(a,c);
    var preview=calculate(draft,rules,List.of());
    var one=new Target(Level.SERVICE,alpha,a.applicationId(),null,null,null);
    var two=new Target(Level.OBJECT,beta,null,null,null,null);
    var work=new Request(UUID.randomUUID(),Kind.WORK,"Inspect roof","Check roof damage",null,null,
        null,null,null,List.of(Field.IMAGES),List.of(one,two));
    var saved=ChecklistRequests.validate(draft,preview,List.of(work));
    assertEquals(1,saved.size());
    assertEquals(2,saved.getFirst().original().targets().size());
    assertEquals("PENDING",saved.getFirst().reviewStatus());
    assertNull(saved.getFirst().original().images());
    var many=java.util.stream.IntStream.range(0,11).mapToObj(i->new Request(UUID.randomUUID(),Kind.WORK,
        "Inspect roof "+i,"Check roof damage",null,null,null,null,null,List.of(),List.of(one))).toList();
    var warnings=new HashSet<String>();
    ChecklistRequests.limits(ChecklistRequests.validate(draft,preview,many.subList(0,10)),
        preview,new HashSet<>(),warnings);
    assertTrue(warnings.contains("REQUEST_COUNT_WARNING"));
    assertThrows(ApiException.class,()->ChecklistRequests.validate(draft,preview,many));
    assertThrows(ApiException.class,()->ChecklistRequests.validate(draft,preview,List.of(work,work)));
    java.util.function.Function<Target,Request> advice=t->new Request(UUID.randomUUID(),Kind.ADVICE,
        "Ask manager","Which evidence?",null,null,null,null,null,List.of(),List.of(t));
    var valid=new Target(Level.EVIDENCE,alpha,a.applicationId(),"GEN01","MAIN",null);
    assertEquals("REQUESTED",ChecklistRequests.validate(draft,preview,List.of(advice.apply(valid))).getFirst().adviceStatus());
    for(var bad:List.of(new Target(Level.SERVICE,beta,a.applicationId(),null,null,null),
        new Target(Level.POI,alpha,a.applicationId(),null,null,UUID.randomUUID()),
        new Target(Level.EVIDENCE,alpha,a.applicationId(),"GEN01","UNKNOWN",null)))
      assertThrows(ApiException.class,()->ChecklistRequests.validate(draft,preview,List.of(advice.apply(bad))));
  }
  @Test void dropSixRetainsExplicitTen() {
    var list=List.of(new Rule(1,first,null,"GEN01",1,"A","A","IMAGE",
        new Policy(Mode.REQUIRED,new Range(4,4,12),null,null)),
        new Rule(2,second,null,"GEN01",1,"A","A","IMAGE",
        new Policy(Mode.RECOMMENDED,new Range(6,6,12),null,null)));
    assertEquals(6,calculate(body(a,b),list,List.of()).order().totals().images());
    var drop=new Choice(b.applicationId(),"GEN01",DESELECTED,null);
    assertEquals(4,calculate(body(a,b),list,List.of(drop)).order().totals().images());
    var explicit=new Choice(b.applicationId(),"GEN01",DESELECTED,null,
        List.of(new EvidencePlan.Input("MAIN",null,10,null,null,null)));
    var changed=calculate(body(a,b),list,List.of(explicit));
    assertEquals(10,changed.order().totals().images());
    var invalid=new Choice(b.applicationId(),"GEN01",DESELECTED,null,
        List.of(new EvidencePlan.Input("UNKNOWN",null,10,null,null,null)));
    assertThrows(ApiException.class,()->calculate(body(a,b),list,List.of(invalid)));
    assertTrue(changed.blocking().contains("UNCOVERED"));
  }
  @Test void authorizedExceptionKeepsRequirementAndInternalRulesStayHidden() {
    var count=new Range(1,2,3);
    var list=List.of(
        new Rule(1,first,null,"GEN01",1,"A","A","IMAGE",
            new Policy(Mode.REQUIRED,count,null,null,null,Library.SERVICE_ONLY,true)),
        new Rule(2,first,null,"PRIVATE",1,"B","B","IMAGE",
            new Policy(Mode.OPTIONAL,count,null,null,null,Library.INTERNAL_ONLY,false)),
        new Rule(3,first,null,"EXTRA",1,"C","C","IMAGE",
            new Policy(Mode.OPTIONAL,count,null,null,null,Library.REVIEW_REQUIRED,false)));
    var exception=new Choice(a.applicationId(),"GEN01",DEFAULT,null,null,"Không thể tiếp cận","Ghi chú");
    assertThrows(ApiException.class,()->calculate(body(a),rules,List.of(exception)));
    assertThrows(ApiException.class,()->calculate(body(a),list,List.of(
        new Choice(a.applicationId(),"GEN01",DEFAULT,null,null,"  ",null))));
    assertThrows(ApiException.class,()->calculate(body(a),list,List.of(
        new Choice(a.applicationId(),"PRIVATE",SELECTED,null))));
    var v=calculate(body(a),list,List.of(exception));
    assertEquals(2,v.tasks().size());
    assertEquals(List.of(a.applicationId()),v.advice());
    assertEquals(2,v.order().totals().images());
    var addon=calculate(body(a),list,List.of(new Choice(a.applicationId(),"EXTRA",SELECTED,null)));
    assertEquals(4,addon.order().totals().images());
    assertEquals(List.of(a.applicationId()),addon.advice());
  }
  final UUID alpha=UUID.randomUUID(), beta=UUID.randomUUID();
  final UUID first=UUID.fromString("00000000-0000-4000-8000-000000000001");
  final UUID second=UUID.fromString("00000000-0000-4000-8000-000000000002");
  final Application a=app(alpha,first), b=app(alpha,second), c=app(beta,first);
  Application app(UUID obj,UUID service) {
    return new Application(UUID.randomUUID(),obj,ObjectServiceContract.Source.CATALOG,service,null,
        "","","","","",List.of(),false,false,List.of(),List.of());
  }
  Body body(Application... apps) {
    var items=List.of(alpha,beta).stream().map(id->new Item(id,"BUILDING",id.toString(),"",
        Shape.POLYGON,null,Map.of())).toList();
    return new Body(Step.SERVICES,1,null,items,Map.of(),2,1L,List.of(apps),List.of(),List.of());
  }
  Rule rule(UUID service,String code,Mode mode,String type) {
    var cond=mode==Mode.CONDITIONAL?new Condition("FLOORS",Op.GTE,2):null;
    return new Rule(1,service,type,code,1,"Cùng tên","Same","IMAGE",new Policy(mode,new Range(1,1,3),null,cond));
  }
  final List<Rule> rules=List.of(rule(first,"GEN01",Mode.REQUIRED,null),rule(second,"GEN01",Mode.RECOMMENDED,null));
  @Test void descriptionsRespectObjectOverridesBeforeSelectingAService() {
    var jdbc=org.mockito.Mockito.mock(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class);
    var published=List.of(rule(first,"GEN01",Mode.OPTIONAL,null),
        rule(first,"GEN01",Mode.CONDITIONAL,"BUILDING"),
        rule(first,"GEN08",Mode.OPTIONAL,null),rule(first,"GEN08",Mode.NOT_APPLICABLE,"SPORTS"));
    org.mockito.Mockito.when(jdbc.query(org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyMap(),
        org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Rule>>any())).thenReturn(published);
    var items=List.of(new Item(alpha,"BUILDING","A","",Shape.POLYGON,null,Map.of("FLOORS",new Answer(false,3))),
        new Item(beta,"SPORTS","B","",Shape.POLYGON,null,Map.of()));
    var details=new ChecklistPreview(jdbc).descriptions(items,
        Map.of("BUILDING",List.of(first),"SPORTS",List.of(first))).get(first);
    assertEquals(List.of(Outcome.REQUIRED,Outcome.OPTIONAL),details.get(alpha).stream().map(Description::outcome).toList());
    assertEquals(List.of("GEN01"),details.get(beta).stream().map(Description::code).toList());
  }
  @Test void stableAndScoped() {
    var view=calculate(body(a,b,c),rules,List.of());
    assertEquals(view,calculate(body(c,b,a),rules.reversed(),List.of()));
    assertEquals(2,view.tasks().size());
    assertEquals(3,view.tasks().stream().mapToInt(t->t.sources().size()).sum());
    assertTrue(view.uncovered().isEmpty());
  }
  @Test void explicitIntentAndSplit() {
    var drop=new Choice(b.applicationId(),"GEN01",DESELECTED,null);
    var result=calculate(body(a,b),rules,List.of(drop));
    assertEquals(List.of(b.applicationId()),result.uncovered());
    assertEquals(1,result.tasks().getFirst().sources().stream().filter(Source::selected).count());
    assertThrows(ApiException.class,()->calculate(body(a,b),rules,List.of(drop,drop)));
    assertThrows(ApiException.class,()->calculate(body(a),rules,List.of(drop)));
    assertThrows(ApiException.class,()->calculate(body(a),rules,List.of(new Choice(a.applicationId(),"GEN01",DESELECTED,null))));
    assertEquals(2,calculate(body(a,b),rules,List.of(new Choice(a.applicationId(),"GEN01",DEFAULT,"Khác giờ"))).tasks().size());
  }
  @Test void neverMergeNamesAndRespectOverrides() {
    var list=List.of(rule(first,"A",Mode.OPTIONAL,null),rule(first,"B",Mode.CONDITIONAL,null),
        rule(first,"C",Mode.NOT_APPLICABLE,"BUILDING"),rule(first,"C",Mode.REQUIRED,null));
    var v=calculate(body(a),list,List.of());
    assertEquals(2,v.tasks().size());
    assertTrue(v.tasks().stream().allMatch(Task::similar));
    assertTrue(v.tasks().stream().flatMap(t->t.sources().stream()).noneMatch(Source::selected));
    assertEquals(List.of(a.applicationId()),v.advice());
  }
  @Test void conditionalAndDifferentFocus() {
    var obj=new Item(alpha,"BUILDING","Alpha","",Shape.POLYGON,null,Map.of("FLOORS",new Answer(false,3)));
    var conditional=rule(first,"GEN01",Mode.CONDITIONAL,"BUILDING");
    var changed=new Application(b.applicationId(),alpha,b.sourceType(),second,null,"","","roof","","",
        List.of(),false,false,List.of(),List.of());
    var result=calculate(body(a,changed).withObjects(Step.SERVICES,List.of(obj),Map.of()),
        List.of(conditional,rules.getLast()),List.of());
    assertEquals(2,result.tasks().size());
    assertTrue(result.advice().isEmpty());
    assertTrue(result.tasks().stream().flatMap(x->x.sources().stream())
        .anyMatch(s->s.conditional() && s.outcome()==Outcome.REQUIRED));
  }
  @Test void allowsCustomWorkToOverrideRequiredSuggestionAndCoverService() {
    var draft=body(a);
    var custom=new Request(UUID.randomUUID(),Kind.WORK,"Custom overview","Fly 40m above entrance","Clear view",
        null,4,0,null,List.of(),List.of(new Target(Level.SERVICE,alpha,a.applicationId(),null,null,null)),
        null,"Top-down","GEN01");
    var overrides=ChecklistRequests.customOverrides(draft,List.of(custom));
    var drop=new Choice(a.applicationId(),"GEN01",DESELECTED,null);
    var result=calculate(draft,rules,List.of(drop),List.of(),overrides);
    var uncovered=new ArrayList<>(result.uncovered());
    var snapshots=ChecklistRequests.validate(draft,result,List.of(custom));
    ChecklistRequests.applyCoverage(draft,snapshots,uncovered);
    assertTrue(uncovered.isEmpty());
    assertEquals(0,result.order().totals().images());
    assertEquals("GEN01",snapshots.getFirst().original().sourceCode());
    assertEquals("Top-down",snapshots.getFirst().original().angles());
    var freeDrop=calculate(draft,rules,List.of(drop),List.of(),Set.of(),true);
    assertTrue(freeDrop.uncovered().contains(a.applicationId()));
  }
  @Test void freeEditSelectsAllSuggestionsRegardlessOfLegacyMode() {
    var mixed=List.of(
        rule(first,"GEN01",Mode.REQUIRED,null),
        rule(first,"GEN02",Mode.RECOMMENDED,null),
        rule(first,"GEN07",Mode.OPTIONAL,null));
    var result=calculate(body(a),mixed,List.of(),List.of(),Set.of(),true);
    assertEquals(3,result.tasks().size());
    assertTrue(result.tasks().stream().flatMap(t->t.sources().stream()).allMatch(Source::selected));
    assertTrue(result.tasks().stream().flatMap(t->t.sources().stream())
        .allMatch(s->s.outcome()==Outcome.RECOMMENDED));
  }
}
