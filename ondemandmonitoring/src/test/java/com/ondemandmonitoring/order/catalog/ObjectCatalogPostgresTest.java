package com.ondemandmonitoring.order.catalog;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.math.BigDecimal;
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
class ObjectCatalogPostgresTest {
  @Configuration
  @EnableMethodSecurity
  @EnableTransactionManagement(proxyTargetClass = true)
  @Import({
    ObjectCatalogSchema.class,
    ObjectCatalogRepository.class,
    ObjectCatalogService.class,
    AdminObjectCatalogController.class,
    CustomerObjectCatalogController.class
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

  private final String schema = "p2_" + UUID.randomUUID().toString().replace("-", "");
  private final String url = System.getenv("ODMS_TEST_JDBC_URL");

  private DriverManagerDataSource dataSource(String suffix) {
    return new DriverManagerDataSource(
        url + suffix, System.getenv("ODMS_TEST_DB_USER"), System.getenv("ODMS_TEST_DB_PASSWORD"));
  }

  private final AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
  private ObjectCatalogService service;

  @BeforeEach
  void prepare() throws Exception {
    new JdbcTemplate(dataSource("")).execute("CREATE SCHEMA " + schema);
    ctx.registerBean(DriverManagerDataSource.class, () -> dataSource("?currentSchema=" + schema));
    TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
        ctx, "odms.objects.admin-enabled=true", "odms.objects.wizard-enabled=true");
    ctx.register(Config.class);
    ctx.refresh();
    ctx.getBean(ObjectCatalogSchema.class).run(null);
    service = ctx.getBean(ObjectCatalogService.class);
    role("ADMIN");
  }

  @AfterEach
  void cleanup() {
    SecurityContextHolder.clearContext();
    ctx.close();
    new JdbcTemplate(dataSource("")).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  }

  @Test
  void permissionsAndValidation() throws Exception {
    var admin = ctx.getBean(AdminObjectCatalogController.class);
    var customer = ctx.getBean(CustomerObjectCatalogController.class);
    assertThrows(AccessDeniedException.class, customer::catalog);
    var mvc =
        MockMvcBuilders.standaloneSetup(admin, customer)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    var path = "/api/admin/monitoring-objects";
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.types.length()").value(13))
        .andExpect(jsonPath("$.data.fields.length()").value(42))
        .andExpect(jsonPath("$.data.mappings.length()").value(11));
    mvc.perform(post(path + "/fields?version=1").contentType("application/json").content("{}"))
        .andExpect(status().isBadRequest());
    var limits = new ObjectMapper().writeValueAsString(service.catalog().settings());
    mvc.perform(put(path + "/settings?version=1").contentType("application/json").content(limits))
        .andExpect(status().isOk());
    mvc.perform(put(path + "/settings?version=1").contentType("application/json").content(limits))
        .andExpect(status().isConflict());
    role("CUSTOMER");
    assertThrows(AccessDeniedException.class, admin::catalog);
    assertThrows(AccessDeniedException.class, () -> admin.deleteType(2, "BUILDING"));
    mvc.perform(get("/api/monitoring-objects/catalog"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.mappings").doesNotExist());
    role("MANAGER");
    assertThrows(AccessDeniedException.class, admin::catalog);
  }

  @Test
  void bindingsHistoryAndRestart() throws Exception {
    var field =
        new Field("TEST_FIELD", "Mới", "New", "", "", Kind.TEXT, "", null, null, List.of(), true);
    service.saveField(1, null, field);
    var type =
        new ObjectType(
            "TEST_TYPE",
            "Tên",
            "Name",
            "",
            "",
            "📍",
            "#abcdef",
            1,
            true,
            true,
            BigDecimal.ONE,
            BigDecimal.ONE,
            List.of(new Binding("TEST_FIELD", true), new Binding("HEIGHT", false)));
    service.saveType(2, null, type);
    assertThrows(ApiException.class, () -> service.saveType(3, null, type));
    assertThrows(ApiException.class, () -> service.delete(3, "TEST_FIELD", false));
    assertThrows(ApiException.class, () -> service.delete(3, "WHOLE_AREA", true));
    assertThrows(ApiException.class, () -> service.delete(3, "OTHER", true));
    assertThrows(ApiException.class, () -> service.delete(3, "SPORTS", true));
    var disabled =
        new Field("TEST_FIELD", "Mới", "New", "", "", Kind.TEXT, "", null, null, List.of(), false);
    service.saveField(3, "TEST_FIELD", disabled);
    assertEquals(
        List.of(new Binding("HEIGHT", false)), service.selection().types().getFirst().fields());
    ctx.getBean(ObjectCatalogSchema.class).run(null);
    assertEquals(type, service.catalog().types().getFirst());
    assertEquals(4, service.catalog().version());
    service.delete(4, "TEST_TYPE", true);
    service.delete(5, "TEST_FIELD", false);
    var jdbc = ctx.getBean(JdbcTemplate.class);
    assertEquals(
        5,
        jdbc.queryForObject(
            "select count(*) from monitoring_object_config_history where actor_id='test-admin'",
            Integer.class));
  }

  @Test
  void invalidRulesAndLimitsRollBack() throws Exception {
    var before = service.catalog();
    var bad = new Limits(true, 90, 20, 80, 10, 50, 90, 20, 15, 1, 5, 30, 10, 100, 20);
    assertThrows(ApiException.class, () -> service.saveLimits(1, bad));
    var mapping = before.mappings().getFirst();
    assertThrows(
        ApiException.class,
        () -> service.saveRules(1, new Rules(List.of(mapping, mapping), List.of())));
    var whole = new Relation("WHOLE_AREA", "SPORTS", Decision.ALLOW);
    assertThrows(
        ApiException.class, () -> service.saveRules(1, new Rules(List.of(), List.of(whole))));
    assertEquals(before, service.catalog());
    var rule = new Relation("GREEN_SPACE", "WATER", Decision.ALLOW);
    service.saveRules(1, new Rules(List.of(), List.of(rule)));
    service.delete(2, "SPORTS", true);
    ctx.getBean(ObjectCatalogSchema.class).run(null);
    assertEquals(12, service.catalog().types().size());
    assertEquals(List.of(rule), service.catalog().relations());
    assertTrue(service.catalog().mappings().isEmpty());
  }
}
