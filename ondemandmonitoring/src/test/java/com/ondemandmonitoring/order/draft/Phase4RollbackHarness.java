package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ondemandmonitoring.auth.port.out.IdentityProviderPort;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Copy this test alone to the fallback checkout. Do not depend on any new application class. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "server.address=127.0.0.1", "spring.datasource.url=${P418_JDBC_URL}",
    "spring.jpa.hibernate.ddl-auto=validate", "app.media.sqs.enabled=false",
    "app.media.reconciliation.enabled=false", "app.media.derivatives.enabled=false",
    "app.storage-cleanup.enabled=false", "mission.replanning.enabled=false",
    "odms.object-services.submit-enabled=false", "odms.object-checklists.enabled=false"
})
@EnabledIfEnvironmentVariable(named="P418_JDBC_URL",
    matches="jdbc:postgresql://127[.]0[.]0[.]1:(?!5433/)[0-9]+/odms_p418_(before|after)_copy")
class Phase4RollbackHarness {
  @MockitoBean(name="cognitoAccessTokenDecoder") JwtDecoder decoder;
  @MockitoBean(name="cognitoIdTokenDecoder") JwtDecoder idDecoder;
  @MockitoBean IdentityProviderPort provider;
  @MockitoBean software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient cognito;
  @MockitoBean software.amazon.awssdk.services.s3.S3Client storage;
  @MockitoBean software.amazon.awssdk.services.s3.presigner.S3Presigner signer;
  @MockitoBean org.springframework.scheduling.TaskScheduler scheduler;
  @Autowired JdbcTemplate db;
  @Value("${local.server.port}") int port;

  @Test void readCurrentRevision() throws Exception {
    String name=db.queryForObject("select current_database()", String.class);
    assertTrue(System.getenv("P418_JDBC_URL").endsWith("/"+name));
    boolean after=name.equals("odms_p418_after_copy");
    var repeated=db.queryForList("""
        select i.order_id from order_checklist_items i
        join orders o on o.id=i.order_id and i.checklist_revision=o.checklist_revision
        join order_checklist_item_sources s on s.scope_id=i.scope_revision_id and s.item_key=i.item_key
        group by i.order_id,s.code having count(distinct i.object_id)>1
        """,String.class);
    assertEquals(after,!repeated.isEmpty());
    var legacy=db.queryForList("""
        select distinct i.order_id from order_checklist_items i
        join orders o on o.id=i.order_id and i.checklist_revision=o.checklist_revision
        where i.item_key is null order by i.order_id
        """,String.class);
    assertFalse(legacy.isEmpty());
    var client=HttpClient.newHttpClient();
    var token=UUID.randomUUID().toString();
    var email="seed.manager@odms.local";
    var sub=db.queryForObject("select i.cognito_sub from user_identities i join users u on i.user_id=u.id where u.email=?",String.class,email);
    when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token).header("typ","JWT")
        .claim("email",email).claim("cognito:groups",List.of("MANAGER")).subject(sub).build());
    var ids=new LinkedHashSet<>(legacy);
    ids.addAll(repeated);
    for(String id:ids){
      var expected=db.queryForList("""
          select i.id from order_checklist_items i join orders o on o.id=i.order_id
          where i.order_id=? and i.checklist_revision=o.checklist_revision
          """,String.class,id);
      var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/orders/"+id))
          .header("Authorization","Bearer "+token).build();
      var response=client.send(request,HttpResponse.BodyHandlers.ofString());
      assertEquals(200,response.statusCode(),"legacy="+legacy.contains(id));
      var rows=new tools.jackson.databind.ObjectMapper().readTree(response.body()).path("data").path("checklistItems");
      var actual=new HashSet<String>();
      rows.forEach(row->actual.add(row.path("id").asText()));
      assertEquals(expected.size(),rows.size());
      assertEquals(new HashSet<>(expected),actual);
    }
    System.out.println("P418 legacy="+legacy.size()+" repeated="+repeated.size());
  }
}
