package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Starts a second context on the same isolated F04 database with draft and review gates off. */
@EnabledIfEnvironmentVariable(named="P312_JDBC_URL",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_p312_copy")
class Phase3RollbackHarness extends Phase3AcceptanceHarness {
  @DynamicPropertySource
  static void rollback(DynamicPropertyRegistry p) {
    p.add("odms.objects.wizard-enabled",()->false);
    p.add("odms.objects.scope-read-enabled",()->true);
    p.add("odms.object-services.draft-enabled",()->false);
    p.add("odms.object-services.review-enabled",()->false);
    p.add("odms.object-services.admin-enabled",()->false);
  }

  @Override @Test void browser() throws Exception {
    assertEquals("odms_p312_copy",db.queryForObject("select current_database()",String.class));
    var id=db.queryForObject("select order_id from order_scope_revisions where reason='P312 fixture' limit 1",String.class);
    String revision=scopes.head(id).toString();
    var api=HttpClient.newHttpClient();
    for (String role:List.of("CUSTOMER","MANAGER")) {
      var token=UUID.randomUUID().toString();
      var email="seed."+role.toLowerCase(Locale.ROOT)+"@odms.local";
      var subject=db.queryForObject("select i.cognito_sub from user_identities i join users u on i.user_id=u.id where u.email=?",String.class,email);
      when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token).header("typ","JWT")
          .claim("email",email).claim("cognito:groups",List.of(role)).subject(subject).build());
      var order="/orders/"+id;
      var scope=order+"/scope-revisions/"+revision;
      for(String path:List.of("/monitoring-objects/service-features",order,scope,scope+"/review-issues","/order-drafts")){
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api"+path))
            .header("Authorization","Bearer "+token).build();
        var response=api.send(request,HttpResponse.BodyHandlers.ofString());
        if (path.equals("/order-drafts") && role.equals("CUSTOMER")) {
          assertEquals(200,response.statusCode());
          var list=ScopeRepository.JSON.readTree(response.body()).get("data");
          assertTrue(list.isArray() && !list.isEmpty());
          var write=HttpRequest.newBuilder(request, (key,value)->true)
              .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build();
          assertTrue(Set.of(403,404,405).contains(api.send(write,HttpResponse.BodyHandlers.discarding()).statusCode()));
          continue;
        }
        if (path.endsWith("review-issues") || path.equals("/order-drafts")) {
          assertTrue(Set.of(403,404).contains(response.statusCode()),path+" "+response.statusCode());
          continue;
        }
        assertEquals(200,response.statusCode(),path);
        var data=ScopeRepository.JSON.readTree(response.body()).get("data");
        if(path.equals(scope)) assertEquals(3,data.get("body").get("serviceApplications").size());
        else if(path.equals(order)){
          assertEquals("OBJECT_SERVICES",data.get("serviceModel").asText());
          assertFalse(data.hasNonNull("managerReview"));
        } else {
          assertTrue(data.get("read").asBoolean());
          for(String gate:List.of("submit","review","draft"))assertFalse(data.get(gate).asBoolean());
        }
      }
    }
  }
}
