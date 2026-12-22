package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ondemandmonitoring.auth.port.out.IdentityProviderPort;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/** Opt-in, loopback only. No controllers or test credentials in the application jar. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
  "server.address=127.0.0.1","spring.datasource.url=${P312_JDBC_URL}",
  "spring.jpa.hibernate.ddl-auto=validate","app.media.sqs.enabled=false",
  "app.media.reconciliation.enabled=false","app.media.derivatives.enabled=false",
  "app.storage-cleanup.enabled=false","mission.replanning.enabled=false",
  "odms.objects.admin-enabled=true","odms.objects.wizard-enabled=true",
  "odms.object-services.admin-enabled=true","odms.object-services.read-enabled=true",
  "odms.object-services.review-enabled=true","odms.object-services.draft-enabled=true",
  "odms.object-services.submit-enabled=false"})
@EnabledIfEnvironmentVariable(named="P312_JDBC_URL",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_p312_copy")
class Phase3AcceptanceHarness {
  @MockitoBean(name="cognitoAccessTokenDecoder") JwtDecoder decoder;
  @MockitoBean(name="cognitoIdTokenDecoder") JwtDecoder idDecoder;
  @MockitoBean IdentityProviderPort provider;
  @MockitoBean software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient cognito;
  @MockitoBean software.amazon.awssdk.services.s3.S3Client storage;
  @MockitoBean software.amazon.awssdk.services.s3.presigner.S3Presigner signer;
  @MockitoBean org.springframework.scheduling.TaskScheduler scheduler;
  @Autowired JdbcTemplate db;
  @Autowired OrderDraftRepository drafts;
  @Autowired ScopeRepository scopes;
  @Autowired ObjectCatalogService catalog;
  @Autowired MonitoringAreaService areas;
  @Autowired TransactionTemplate transaction;
  @Value("${local.server.port}") int port;

  @Test void browser() throws Exception {
    assertEquals("odms_p312_copy",db.queryForObject("select current_database()",String.class));
    Path work=Path.of("target","p312");
    Files.createDirectories(work);
    for (var name : List.of("draft","order","done")) Files.deleteIfExists(work.resolve(name));
    var sessions=new Properties();
    for(String role:List.of("ADMIN","CUSTOMER","MANAGER")) {
      var token=UUID.randomUUID().toString();
      var email="seed."+role.toLowerCase(Locale.ROOT)+"@odms.local";
      var subject=db.queryForObject("select i.cognito_sub from user_identities i join users u on i.user_id=u.id where u.email=?",String.class,email);
      when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token).header("typ","JWT")
        .claim("email",email).claim("cognito:groups",List.of(role)).subject(subject).build());
      sessions.setProperty(role,token);
    }
    var session=work.resolve("session.properties");
    sessions.setProperty("port",Integer.toString(port));
    try {
      try(var stream=Files.newOutputStream(session)){sessions.store(stream,null);}
      for(int i=0;i<1800;i++){
        if(Files.exists(work.resolve("done"))){
          assertEquals("ok",Files.readString(work.resolve("done")).trim());
          assertTrue(Files.exists(work.resolve("order")));
          return;
        }
        var request=work.resolve("draft");
        if(Files.exists(request)){
          UUID id=UUID.fromString(Files.readString(request).trim());
          Files.delete(request);
          String order=transaction.execute(status->fixture(id));
          Files.writeString(work.resolve("order"),order);
        }
        Thread.sleep(500);
      }
      fail("Browser did not complete");
    } finally { Files.deleteIfExists(session); }
  }

  private String fixture(UUID draft) {
    var actor=db.queryForObject("select id from users where email='seed.customer@odms.local'",String.class);
    var body=drafts.get(actor,draft).body();
    assertEquals(OrderDraft.Step.SERVICES_READY,body.step());
    var id=UUID.randomUUID().toString();
    db.execute("""
      DO $$ DECLARE o orders%%ROWTYPE; BEGIN
        SELECT * INTO STRICT o FROM orders WHERE order_status='PENDING' LIMIT 1;
        o.id:='%s'; o.order_code:='P312-'||left(o.id,8);
        o.user_id:=(SELECT id FROM users WHERE email='seed.customer@odms.local');
        o.service_model:='OBJECT_SERVICES'; o.service_id:=NULL;
        INSERT INTO orders SELECT o.*;
      END $$;
      """.formatted(id));
    var assessment=areas.checkRegion(MonitoringAreaService.parse(body.area().coverageArea()));
    scopes.append(id,actor,"P312 fixture",null,body,catalog.selection(),assessment,
        DraftGeometry.inspect(body,catalog.catalog(),Map.of(),null,null,0));
    return id;
  }
}
