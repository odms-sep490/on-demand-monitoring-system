package com.ondemandmonitoring.contract.template;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.order.service.IOrderAuthorizationService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@EnabledIfEnvironmentVariable(named="ODMS_TEMPLATE_TEST_DB", matches="odms_tpl_[a-z0-9_]+")
class ContractTemplatePostgresTest {
  @Configuration
  @EnableTransactionManagement
  @EnableMethodSecurity
  @Import({ContractTemplateService.class, ContractTemplateRepository.class,
      ContractTemplateStorage.class, ContractTemplateSchema.class, ObjectCleanupOutbox.class,
      AdminContractTemplateController.class, OrderContractTemplateController.class})
  static class Config {
    @Bean JdbcTemplate jdbc(DriverManagerDataSource ds) { return new JdbcTemplate(ds); }
    @Bean DataSourceTransactionManager tx(DriverManagerDataSource ds) { return new DataSourceTransactionManager(ds); }
    @Bean ObjectCleanupProperties cleanupProperties() { return new ObjectCleanupProperties(); }
    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean IMediaObjectStorage storage() { return mock(IMediaObjectStorage.class); }
    @Bean AuthenticatedUserResolver actor() { return mock(AuthenticatedUserResolver.class); }
    @Bean OrderRepository orders() { return mock(OrderRepository.class); }
    @Bean IOrderAuthorizationService orderAuthorizationService() { return mock(IOrderAuthorizationService.class); }
  }

  private static void role(String role) {
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
        "tester",null,List.of(new SimpleGrantedAuthority("ROLE_"+role))));
  }

  @Test void lifecycleWithRealTransactionsAndIsolatedStorage() throws Exception {
    var url = System.getenv("ODMS_TEMPLATE_TEST_JDBC_URL");
    assertTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:(?!5433/)[0-9]+/" + System.getenv("ODMS_TEMPLATE_TEST_DB")));
    var ds = new DriverManagerDataSource(url, System.getenv("ODMS_TEMPLATE_TEST_DB_USER"),
        System.getenv("ODMS_TEMPLATE_TEST_DB_PASSWORD"));
    var db = new JdbcTemplate(ds);
    assertEquals(System.getenv("ODMS_TEMPLATE_TEST_DB"), db.queryForObject("select current_database()",String.class));
    String schema = "ct_" + UUID.randomUUID().toString().replace("-","");
    db.execute("CREATE SCHEMA " + schema);
    try (var ctx = new AnnotationConfigApplicationContext()) {
      db.execute("CREATE TABLE "+schema+".users (id varchar(36) primary key, full_name varchar(100))");
      db.execute("INSERT INTO "+schema+".users VALUES ('actor', 'Test Admin')");
      String bootstrap = new org.springframework.core.io.ClassPathResource("seeddata/migrations/bootstrap_after_hibernate.sql")
          .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
      int start = bootstrap.indexOf("CREATE TABLE IF NOT EXISTS public.object_cleanup_outbox");
      db.execute(bootstrap.substring(start, bootstrap.indexOf(";", start) + 1).replace("public.",schema+"."));
      var scoped = new DriverManagerDataSource(url+"?currentSchema="+schema, ds.getUsername(), ds.getPassword());
      ctx.registerBean(DriverManagerDataSource.class, () -> scoped);
      ctx.register(Config.class);
      ctx.refresh();
      var init = ctx.getBean(ContractTemplateSchema.class);
      init.run(null);
      init.run(null);
      var jdbc = ctx.getBean(JdbcTemplate.class);
      var orders = ctx.getBean(OrderRepository.class);
      var order = new Order();
      order.setOrderCode("ORD-20261215-ABC123");
      when(orders.findById("ord")).thenReturn(Optional.of(order));
      when(ctx.getBean(IOrderAuthorizationService.class).canViewOrder("ord")).thenReturn(true);
      when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("actor");
      var storage = ctx.getBean(IMediaObjectStorage.class);
      var file = ContractDocxValidatorTest.sample(null);
      when(storage.bucket()).thenReturn("test");
      when(storage.inspect(eq("test"),anyString())).thenReturn(
          new IMediaObjectStorage.StoredObjectInfo(file.getSize(),ContractDocxValidator.MIME,Map.of()));
      when(storage.createPresignedDownloadUrl(eq("test"),anyString(),anyString())).thenReturn("https://example.invalid/a");
      var service = ctx.getBean(ContractTemplateService.class);
      var mvc = MockMvcBuilders.standaloneSetup(ctx.getBean(AdminContractTemplateController.class),
          ctx.getBean(OrderContractTemplateController.class)).build();
      String admin="/api/admin/contract-templates";
      String path="/api/orders/ord/contract-template";
      role("CUSTOMER");
      assertThrows(AccessDeniedException.class, service::list);
      assertThrows(AccessDeniedException.class, () -> service.current("ord"));
      role("MANAGER");
      assertThrows(AccessDeniedException.class, service::list);
      assertThrows(AccessDeniedException.class, () -> service.current("other"));
      assertTrue(service.current("ord").isEmpty());
      role("ADMIN");
      mvc.perform(multipart(admin).file(file).param("name","First").param("activate","true"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"))
          .andExpect(jsonPath("$.data.s3Key").doesNotExist());
      var first = service.list().getFirst();
      assertEquals(1,first.versionNumber());
      String key = "order-contracts/templates/" + first.id() + "/template.docx";
      verify(storage).put(eq("test"),eq(key),eq(ContractDocxValidator.MIME),eq(file.getSize()),
          any(),eq("contract-template"));
      var guard = ctx.getBean(ContractTemplateStorage.class);
      assertEquals(ObjectCleanupGuard.Decision.REFERENCED, guard.inspect("test",key,first.id().toString()));
      assertEquals(ObjectCleanupGuard.Decision.DEFER, guard.inspect("test",
          "order-contracts/orders/" + first.id() + "/contract.pdf",first.id().toString()));
      var details = new ContractTemplate.Details("Draft",null,"note");
      assertThrows(ApiException.class, () -> service.edit(first.id(),first.version(),details));
      var draft = service.upload(details,file,false);
      var edited = service.edit(draft.id(),0,new ContractTemplate.Details("Updated",null,null));
      assertThrows(ApiException.class, () -> service.activate(draft.id(),0));
      assertEquals("Updated",service.activate(edited.id(),edited.version()).name());
      assertEquals(ContractTemplate.Status.ARCHIVED,service.get(first.id()).status());
      assertTrue(service.download(first.id()).fileName().endsWith("V1.docx"));
      role("MANAGER");
      mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.data.versionNumber").value(2))
          .andExpect(jsonPath("$.data.changeNote").doesNotExist());
      assertThrows(ApiException.class, () -> service.downloadForOrder("ord",first.id()));
      mvc.perform(post(path+"/download").param("templateId",edited.id().toString()))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.fileName")
          .value("Hop-dong-"+order.getOrderCode()+"-V2.docx"));
      role("ADMIN");
      var a=service.upload(details,file,false);
      var b=service.upload(details,file,false);
      try (var pool=Executors.newFixedThreadPool(2)) {
        var gate=new CyclicBarrier(2);
        var futures=List.of(a,b).stream().map(v->pool.submit(()->{
          role("ADMIN");
          gate.await(10,TimeUnit.SECONDS);
          return service.activate(v.id(),0);
        })).toList();
        for (var future:futures) future.get(20,TimeUnit.SECONDS);
      }
      var active=service.list().stream().filter(t->t.status()==ContractTemplate.Status.ACTIVE).toList();
      assertEquals(1,active.size());
      service.archive(active.getFirst().id(),active.getFirst().version());
      assertTrue(service.list().stream().allMatch(t->t.status()==ContractTemplate.Status.ARCHIVED));
      when(storage.inspect(anyString(),anyString())).thenReturn(null);
      assertThrows(ApiException.class, () -> service.download(a.id()));
      when(storage.put(anyString(),anyString(),anyString(),anyLong(),any(),anyString()))
          .thenThrow(new IllegalStateException("upload failure"));
      assertThrows(ApiException.class, () -> service.upload(details,file,true));
      assertEquals(4,service.list().size());
      assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM object_cleanup_outbox WHERE status='PENDING'",Integer.class));
      assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM contract_template_events WHERE action='DOWNLOAD_LINK'",Integer.class));
    } finally {
      SecurityContextHolder.clearContext();
      db.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }
}
