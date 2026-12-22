package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistRuleService.*;
import com.ondemandmonitoring.common.exception.ApiException;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.ondemandmonitoring.order.catalog.ObjectCatalogSchema;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@EnabledIfEnvironmentVariable(named = "ODMS_TEST_JDBC_URL",
    matches = "jdbc:postgresql://127[.]0[.]0[.]1:(?!5433/)[0-9]+/odms_(fixture_verification|p2_copy|p2_empty)")
class ChecklistCatalogPostgresTest {
  private void checkRules(ChecklistCatalogController api, ChecklistCatalogRepository.View catalog, JdbcTemplate db) throws Exception {
    var id = catalog.profiles().stream().filter(p -> p.code().equals("AREA_MONITORING")).findFirst().orElseThrow().id();
    var key = new Key(id,"GEN01",1,"BUILDING");
    var count = new Range(1,2,4);
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    var condition = new Condition("FLOORS",Op.GTE,2);
    var policy = new Policy(Mode.CONDITIONAL,count,null,condition);
    assertEquals(Outcome.CONSULT,policy.evaluate(null));
    assertEquals(Outcome.REQUIRED,policy.evaluate(json.readTree("2")));
    assertEquals(Outcome.NOT_APPLICABLE,policy.evaluate(json.readTree("1")));
    var publish = new Command(key,0,State.PUBLISHED,policy,null);
    role("CUSTOMER");
    assertThrows(AccessDeniedException.class,()->api.preview(publish));
    assertThrows(AccessDeniedException.class,()->api.apply(publish));
    role("ADMIN");
    MockMvcBuilders.standaloneSetup(api).build().perform(get("/api/admin/monitoring-objects/checklist-rules")
        .param("profileId",id.toString()).param("code","GEN01").param("revision","1").param("typeCode","BUILDING"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(0));
    var preview = api.preview(publish).getData();
    var mvc = MockMvcBuilders.standaloneSetup(api).build();
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .post("/api/admin/monitoring-objects/checklist-rules/preview")
        .contentType("application/json").content(json.writeValueAsString(publish)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.next.condition.value").value(2))
        .andExpect(jsonPath("$.data.previewToken").value(preview.previewToken()));
    assertEquals(List.of("BUILDING"),preview.affectedTypes());
    assertEquals(0,api.rules(key).getData().version());
    assertThrows(ApiException.class,()->api.apply(publish));
    for (Policy bad : List.of(new Policy(Mode.REQUIRED,new Range(2,1,3),null,null),
        new Policy(Mode.OPTIONAL,new Range(1,4,3),null,null),
        new Policy(Mode.REQUIRED,new Range(1,4,51),null,null),
        new Policy(Mode.CONDITIONAL,count,null,new Condition("FLOORS",Op.EQ,json.readTree("true"))),
        new Policy(Mode.CONDITIONAL,count,null,new Condition("FLOORS",Op.EQ,json.readTree("-1"))),
        new Policy(Mode.REQUIRED,count,count,null))) {
      assertThrows(ApiException.class,()->api.preview(new Command(key,0,State.PUBLISHED,bad,null)));
    }
    var cmd = new Command(key,0,State.PUBLISHED,policy,preview.previewToken());
    var v = api.apply(cmd).getData();
    assertEquals("test-admin",v.published().actorId());
    var peerId = catalog.profiles().stream().filter(p -> p.code().equals("CONSTRUCTION_PROGRESS"))
        .findFirst().orElseThrow().id();
    var peer = new Key(peerId,"GEN01",1,null);
    var other = new Policy(Mode.REQUIRED,new Range(5,6,7),null,null);
    var warnings = api.preview(new Command(peer,0,State.PUBLISHED,other,null)).getData().warnings();
    assertTrue(warnings.containsAll(List.of("SIMILAR:GEN01","CONFLICT:GEN01")));
    assertTrue(ChecklistRuleService.similar("Chụp mái công trình","Chụp mái công trình chính"));
    var defaultKey = new Key(id,"GEN01",1,null);
    var general = api.preview(new Command(defaultKey,0,State.PUBLISHED,other,null)).getData();
    assertFalse(general.affectedTypes().contains("BUILDING"));
    api.apply(new Command(defaultKey,0,State.PUBLISHED,other,general.previewToken()));
    assertThrows(ApiException.class,()->api.apply(cmd));
    var optional = new Policy(Mode.OPTIONAL,count,null,null);
    var draft = api.preview(new Command(key,v.version(),State.DRAFT,optional,null)).getData();
    var edited = api.apply(new Command(key,v.version(),State.DRAFT,optional,draft.previewToken())).getData();
    assertEquals(policy,edited.published().policy());
    var fixture=new ChecklistPreviewTest();
    var engine=new ChecklistPreview(new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(db));
    var scope=fixture.body(fixture.a,fixture.b);
    assertEquals(List.of(fixture.a.applicationId()),engine.load(scope,List.of()).advice());
    var retire = api.preview(new Command(key,edited.version(),State.RETIRED,null,null)).getData();
    var finalView = api.apply(new Command(key,edited.version(),State.RETIRED,null,retire.previewToken())).getData();
    assertNull(finalView.published());
    assertEquals(other,finalView.fallback().policy());
    var standard=new Policy(Mode.REQUIRED,count,null,null);
    var peerPreview=api.preview(new Command(peer,0,State.PUBLISHED,standard,null)).getData();
    api.apply(new Command(peer,0,State.PUBLISHED,standard,peerPreview.previewToken()));
    var merged=engine.load(scope,List.of());
    assertEquals(1,merged.tasks().size());
    assertEquals(2,merged.tasks().getFirst().sources().size());
    assertTrue(merged.uncovered().isEmpty());
    assertTrue(merged.advice().isEmpty());
    var groups=List.of(
        new EvidencePlan.Group("OVERVIEW",EvidencePlan.Media.IMAGE,new Range(4,4,8),null,null,
            EvidencePlan.Angle.REQUIRED,Set.of("LEFT","FRONT"),0,false,false,0),
        new EvidencePlan.Group("DETAIL",EvidencePlan.Media.IMAGE,new Range(4,4,8),null,null,
            EvidencePlan.Angle.FREE,Set.of(),0,false,false,0));
    var custom=new Policy(Mode.REQUIRED,new Range(8,8,16),null,null,groups);
    var revision=api.rules(defaultKey).getData().version();
    var change=api.preview(new Command(defaultKey,revision,State.PUBLISHED,custom,null)).getData();
    api.apply(new Command(defaultKey,revision,State.PUBLISHED,custom,change.previewToken()));
    var evidence=engine.load(fixture.body(fixture.a),List.of());
    assertEquals(8,evidence.order().totals().images());
    assertEquals(2,evidence.tasks().getFirst().evidence().groups().size());
    var input=new EvidencePlan.Input("OVERVIEW",null,5,null,null,Set.of("LEFT"));
    var edit=new ChecklistPreview.Choice(fixture.a.applicationId(),"GEN01",
        ChecklistContract.Selection.DEFAULT,null,List.of(input));
    var changed=engine.load(fixture.body(fixture.a),List.of(edit));
    assertEquals(9,changed.objects().get(fixture.alpha).totals().images());
    assertTrue(changed.tasks().getFirst().evidence().groups().stream()
        .anyMatch(g->g.issues().contains("ANGLE_MISSING")));
    assertEquals(3,finalView.history().size());
    var service = new Key(id,"GEN08",1,null);
    assertThrows(ApiException.class,()->api.preview(new Command(service,0,State.PUBLISHED,optional,null)));
    var video = new Policy(Mode.RECOMMENDED,count,new Range(10,30,150),null);
    assertTrue(api.preview(new Command(service,0,State.PUBLISHED,video,null)).getData().warnings().contains("SOFT_LIMIT"));
  }

  private DriverManagerDataSource source(String suffix) {
    return new DriverManagerDataSource(System.getenv("ODMS_TEST_JDBC_URL") + suffix,
        System.getenv("ODMS_TEST_DB_USER"), System.getenv("ODMS_TEST_DB_PASSWORD"));
  }

  private void role(String role) {
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
        "test", null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
  }

  @Test void proposalsAreGatedIdempotentAndAdminOnly() throws Exception {
    var schema = "p402_" + UUID.randomUUID().toString().replace("-", "");
    var root = new JdbcTemplate(source(""));
    root.execute("CREATE SCHEMA " + schema);
    try {
      var ds = source("?currentSchema=" + schema + ",public");
      var db = new JdbcTemplate(ds);
      db.execute("""
          CREATE TABLE services(id varchar PRIMARY KEY, code text UNIQUE, is_active boolean,name text,version bigint);
          CREATE TABLE service_checklists(service_id varchar, checklist_id varchar);
          CREATE TABLE checklist_definitions(id varchar,seed_code text UNIQUE,is_active boolean,
              content text,image_assessment_enabled boolean);
          CREATE TABLE service_deliverables(service_id varchar, deliverable_type_id varchar);
          CREATE TABLE deliverable_types(id varchar, is_active boolean, name text);
          INSERT INTO checklist_definitions VALUES ('legacy','S4021',true,'Video',true);
          """);
      for (boolean enabled : List.of(false,true)) {
        try (var ctx = new AnnotationConfigApplicationContext()) {
          ctx.registerBean(DriverManagerDataSource.class, () -> ds);
          TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,
              "odms.objects.admin-enabled=true","odms.objects.wizard-enabled=true",
              "odms.object-services.admin-enabled=true","odms.object-services.read-enabled=true",
              "odms.object-checklists.enabled=" + enabled);
          ctx.register(ObjectServiceAdminPostgresTest.Config.class, ChecklistCatalogRepository.class,
              ChecklistCatalogController.class,ChecklistRuleService.class);
          ctx.refresh();
          var runner = ctx.getBean(ObjectCatalogSchema.class);
          runner.run(null);
          if (!enabled) {
            assertTrue(ctx.getBeansOfType(ChecklistCatalogController.class).isEmpty());
            assertNull(db.queryForObject(
                "select to_regclass(current_schema()||'.checklist_definition_versions')::text", String.class));
            continue;
          }
          runner.run(null);
          var api = ctx.getBean(ChecklistCatalogController.class);
          for (String role : List.of("CUSTOMER","MANAGER","DRONE_OPERATOR")) {
            role(role);
            assertThrows(AccessDeniedException.class,api::get);
          }
          role("ADMIN");
          var view = api.get().getData();
          checkRules(api,view,db);
          assertEquals(38,view.proposals().size());
          assertEquals(28,view.proposals().stream().filter(p->p.stage().equals("PROPOSED")).count());
          assertEquals(21,view.proposals().stream().mapToInt(p->p.origins().size()).sum());
          assertEquals(9,view.profiles().size());
          assertEquals(13,view.types().size());
          for (var profile : view.profiles()) {
            assertFalse(profile.active());
            assertTrue(view.proposals().stream().anyMatch(p->p.profileIds().contains(profile.id())
                && (profile.code().equals("AREA_MONITORING")
                    ? p.code().equals("GEN02") : !p.code().startsWith("GEN"))));
          }
          var video = view.proposals().stream().filter(p->p.code().equals("GEN08")).findFirst().orElseThrow();
          assertNull(video.imageCriterionVi());
          assertEquals("legacy",video.origins().getFirst().definitionId());
          assertTrue(video.origins().getFirst().imageAssessmentEnabled());
          assertEquals(1,db.queryForObject("select count(*) from checklist_definitions", Integer.class));
          assertEquals(0,db.queryForObject("select count(*) from service_checklists", Integer.class));
          MockMvcBuilders.standaloneSetup(api).build()
              .perform(get("/api/admin/monitoring-objects/checklist-proposals"))
              .andExpect(status().isOk()).andExpect(jsonPath("$.data.proposals.length()").value(38));
        }
      }
    } finally {
      SecurityContextHolder.clearContext();
      root.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }
}
