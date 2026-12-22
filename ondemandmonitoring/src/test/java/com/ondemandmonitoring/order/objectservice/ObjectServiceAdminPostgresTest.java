package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalogSchema;
import com.ondemandmonitoring.order.objectservice.AdminServiceConfig.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@EnabledIfEnvironmentVariable(
    named = "ODMS_TEST_JDBC_URL",
    matches =
        "jdbc:postgresql://127[.]0[.]0[.]1:(?!5433/)[0-9]+/odms_(fixture_verification|p2_copy|p2_empty)")
class ObjectServiceAdminPostgresTest {
  @Configuration
  @EnableMethodSecurity
  @EnableTransactionManagement(proxyTargetClass = true)
  @Import({
    ObjectCatalogSchema.class,
    ObjectServiceRepository.class, AdminConfigRepository.class,
    AdminServiceConfigService.class, AdminServiceConfigController.class
  })
  static class Config {
    @Bean
    JdbcTemplate jdbc(DriverManagerDataSource ds) {
      return new JdbcTemplate(ds);
    }

    @Bean
    DataSourceTransactionManager tx(DriverManagerDataSource ds) {
      return new DataSourceTransactionManager(ds);
    }

    @Bean
    AuthenticatedUserResolver actor() {
      var user = mock(AuthenticatedUserResolver.class);
      when(user.getCurrentUserId()).thenReturn("test-admin");
      return user;
    }
  }

  private static void role(String role) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "tester", null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
  }

  private final String schema = "p302_" + UUID.randomUUID().toString().replace("-", "");
  private final String url = System.getenv("ODMS_TEST_JDBC_URL");

  private DriverManagerDataSource dataSource(String suffix) {
    return new DriverManagerDataSource(
        url + suffix, System.getenv("ODMS_TEST_DB_USER"), System.getenv("ODMS_TEST_DB_PASSWORD"));
  }

  private final AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();

  private JdbcTemplate db;
  private AdminServiceConfigController api;
  private static final String PATH = "/api/admin/monitoring-objects/service-config";

  @BeforeEach
  void prepare() throws Exception {
    new JdbcTemplate(dataSource("")).execute("CREATE SCHEMA " + schema);
    ctx.registerBean(DriverManagerDataSource.class, () -> dataSource("?currentSchema=" + schema + ",public"));
    TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,
        "odms.objects.admin-enabled=true", "odms.object-services.admin-enabled=true");
    ctx.register(Config.class);
    ctx.refresh();
    db = ctx.getBean(JdbcTemplate.class);
    db.execute("""
          CREATE TABLE services(id varchar PRIMARY KEY, code text UNIQUE, is_active boolean,name text,version bigint);
          CREATE TABLE service_checklists(service_id varchar, checklist_id varchar);
          CREATE TABLE checklist_definitions(id varchar, is_active boolean, content text);
          CREATE TABLE service_deliverables(service_id varchar, deliverable_type_id varchar);
          CREATE TABLE deliverable_types(id varchar, is_active boolean, name text);
          INSERT INTO services VALUES ('legacy','AREA_MONITORING',true,'Survey',1);
          INSERT INTO service_checklists VALUES ('legacy','c');
          INSERT INTO checklist_definitions VALUES ('c',true,'survey');
          INSERT INTO service_deliverables VALUES ('legacy','d');
          INSERT INTO deliverable_types VALUES ('d',true,'photo');
          """);
    ctx.getBean(ObjectCatalogSchema.class).run(null);
    api = ctx.getBean(AdminServiceConfigController.class);
    role("ADMIN");
  }

  @AfterEach
  void cleanup() {
    SecurityContextHolder.clearContext();
    ctx.close();
    new JdbcTemplate(dataSource("")).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  }

  @Test
  void permissionsAndPreview() throws Exception {
    var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new GlobalExceptionHandler()).build();
    mvc.perform(get(PATH)).andExpect(status().isOk()).andExpect(jsonPath("$.data.cells.length()").value(78));
    var id = api.get().getData().profiles().getFirst().id();
    var json = new ObjectMapper();
    var body = json.createObjectNode().put("expectedVersion",1).put("catalogVersion",1);
    body.putArray("profiles");
    body.putArray("rules");
    var cell = body.putArray("cells").addObject().put("typeCode","BUILDING").put("serviceId",id.toString())
        .put("compatibility","NOT_SUPPORTED").put("displayOrder",2)
        .put("guidanceVi","").put("guidanceEn","").put("reasonVi","").put("reasonEn","");
    mvc.perform(put(PATH+"?preview=true").contentType("application/json").content(body.toString()))
        .andExpect(status().isBadRequest());
    cell.put("reasonVi","Hạn chế").put("reasonEn","Restricted");
    var response = mvc.perform(put(PATH+"?preview=true").contentType("application/json").content(body.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.changes.length()").value(1))
        .andReturn().getResponse();
    assertEquals(1,api.get().getData().settings().version());
    body.put("previewToken",json.readTree(response.getContentAsByteArray()).at("/data/previewToken").asText());
    cell.put("displayOrder",3);
    mvc.perform(put(PATH).contentType("application/json").content(body.toString())).andExpect(status().isConflict());
    cell.put("displayOrder",2);
    mvc.perform(put(PATH).contentType("application/json").content(body.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.config.history[0].actorId").value("test-admin"));
    mvc.perform(put(PATH).contentType("application/json").content(body.toString())).andExpect(status().isConflict());
    for (var role : List.of("CUSTOMER","MANAGER","DRONE_OPERATOR","INSPECTOR","SYSTEM_OPERATOR")) {
      role(role);
      assertThrows(AccessDeniedException.class,api::get);
      assertThrows(AccessDeniedException.class,() -> api.save(false, null));
    }
  }

  @Test
  void onlyOneConcurrentEditorCanCommit() throws Exception {
    var service = ctx.getBean(AdminServiceConfigService.class);
    var config = service.get();
    var id = config.profiles().getFirst().id();
    var start = new java.util.concurrent.CyclicBarrier(2);
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
      for (int position : List.of(55, 66)) {
        var cell = new Cell("OTHER",id,ObjectServicePolicy.Compatibility.RECOMMENDED,position,"","","","");
        var preview = new Command(1,1,List.of(cell),List.of(),List.of(),null,null);
        String token = service.change(preview,true).previewToken();
        var command = new Command(1,1,List.of(cell),List.of(),List.of(),null,token);
        futures.add(pool.submit(() -> {
          start.await(10, java.util.concurrent.TimeUnit.SECONDS);
          try {
            service.change(command,false);
            return true;
          } catch (ApiException conflict) {
            assertEquals(ErrorCode.CONCURRENT_UPDATE,conflict.getErrorCode());
            return false;
          }
        }));
      }
      assertNotEquals(futures.get(0).get(), futures.get(1).get());
    }
    var saved = service.get();
    assertEquals(2,saved.settings().version());
    assertEquals(1,saved.history().size());
    assertEquals(1,saved.history().getFirst().changeCount());
  }

  @Test
  void limitsRespectActiveObjectPolicy() {
    db.update("UPDATE monitoring_object_settings SET settings=jsonb_set(settings,'{objectLimit}','25')");
    var options = new Options(null,new ObjectServicePolicy.Limits(5,20,3,10,80),true,true,true,true,true);
    assertThrows(ApiException.class, () -> api.save(true,
        new Command(1,1,List.of(),List.of(),List.of(),options,null)));
    assertEquals(1,api.get().getData().settings().version());
    assertTrue(api.get().getData().history().isEmpty());
  }

  @Test
  void mixedBatchAndRollback() {
    var config = api.get().getData();
    var p = config.profiles().stream().filter(x -> x.catalogServiceId()!=null).findFirst().orElseThrow();
    var other = config.profiles().stream().filter(x -> x.catalogServiceId()==null).findFirst().orElseThrow();
    var rule = new Combination(other.id(), p.id(), ObjectServicePolicy.Action.BLOCK,"Cấm","Blocked",true);
    var reverse = new Combination(p.id(), other.id(),rule.action(),"Cấm","Blocked",true);
    var edit = new Edit(p.id(),"legacy","Tên","Name","Mô tả","Description",true);
    var options = new Options(p.id(),config.settings().limits(),true,true,true,true,false);
    var cell = new Cell("OTHER",p.id(),ObjectServicePolicy.Compatibility.AVAILABLE,3,"","","","");
    var batch = new Command(1,1,List.of(cell),List.of(edit),List.of(rule),options,null);
    var token = api.save(true,batch).getData().previewToken();
    assertEquals(config,api.get().getData());
    assertThrows(ApiException.class,() -> api.save(true,new Command(1,1,List.of(cell),List.of(edit),
        List.of(rule,reverse),options,null)));
    assertEquals(config,api.get().getData());
    var apply = new Command(1,1,batch.cells(),batch.profiles(),batch.rules(),options,token);
    db.update("UPDATE checklist_definitions SET is_active=false");
    assertThrows(ApiException.class,() -> api.save(false,apply));
    assertThrows(ApiException.class,() -> api.save(true,batch));
    db.update("UPDATE checklist_definitions SET is_active=true");
    assertEquals(config,api.get().getData());
    var saved = api.save(false,apply).getData().config();
    assertEquals(4,saved.history().getFirst().changeCount());
    assertEquals(p.id(),saved.settings().defaultServiceId());
    assertFalse(saved.settings().allowPhotos());
    assertEquals(saved,api.get().getData());
    assertThrows(ApiException.class,() -> api.save(false,apply));
    db.update("UPDATE monitoring_object_settings SET version=2");
    assertThrows(ApiException.class,() -> api.save(true,new Command(2,1,List.of(),List.of(),List.of(),null,null)));
  }
}
