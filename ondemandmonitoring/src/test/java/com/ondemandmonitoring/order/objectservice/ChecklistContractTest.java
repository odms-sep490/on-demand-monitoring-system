package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChecklistContractTest {
  @EnableMethodSecurity
  static class Security {}

  @Test void endpointUsesExistingRolesAndEnvelope() throws Exception {
    try (var ctx = new AnnotationConfigApplicationContext(Security.class, ObjectChecklistFeatures.class)) {
      var controller = ctx.getBean(ObjectChecklistFeatures.class);
      var mvc = MockMvcBuilders.standaloneSetup(controller).build();
      for (String role : new String[]{"CUSTOMER","ADMIN","MANAGER","DRONE_OPERATOR"}) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("fixture", null,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_" + role))));
        if (role.equals("DRONE_OPERATOR")) {
          assertThrows(AccessDeniedException.class, controller::features);
        } else {
          mvc.perform(get("/api/monitoring-objects/checklist-features"))
              .andExpect(status().isOk()).andExpect(jsonPath("$.data.writeV3").value(false))
              .andExpect(jsonPath("$.data.submit").value(false));
        }
      }
    } finally {
      SecurityContextHolder.clearContext();
    }
  }
  private static final String PREFIX = "odms.object-checklists.";

  private static ObjectChecklistFeatures.Flags flags(MockEnvironment env) {
    return new ObjectChecklistFeatures(env).features().getData();
  }

  private static MockEnvironment configured() {
    var env = new MockEnvironment();
    for (String key : new String[]{"enabled","draft-enabled","bulk-enabled","poi-enabled",
        "review-enabled","ai-enabled"}) env.setProperty(PREFIX + key, "true");
    return env;
  }

  @Test void defaultsAndPrerequisitesFailClosed() {
    var off = flags(new MockEnvironment());
    assertFalse(off.enabled() || off.draft() || off.review() || off.bulk() || off.poi()
        || off.ai() || off.submit() || off.writeV3());
    var env = configured();
    assertEquals(off, flags(env));
    env.setProperty("odms.objects.wizard-enabled","true");
    env.setProperty("odms.object-services.read-enabled","true");
    var read = flags(env);
    assertTrue(read.enabled());
    assertFalse(read.draft() || read.bulk() || read.poi() || read.review() || read.ai());
    env.setProperty("odms.object-services.review-enabled","true");
    assertTrue(flags(env).ai());
    env.setProperty(PREFIX + "enabled","false");
    assertEquals(off, flags(env));
  }

  @Test void sharedWireExamplesAndLimits() throws Exception {
    var mapper = new ObjectMapper();
    var fixture = mapper.readTree(getClass().getResourceAsStream("/checklist-v3.fixture.json"));
    var env = configured().withProperty("odms.objects.wizard-enabled", "true")
        .withProperty("odms.object-services.read-enabled","true")
        .withProperty("odms.object-services.draft-enabled","true")
        .withProperty("odms.object-services.review-enabled","true");
    assertEquals(fixture.get("capabilities"), mapper.valueToTree(flags(env)));
    var body = mapper.treeToValue(fixture.get("body"), ChecklistContract.Body.class);
    var problem = mapper.treeToValue(fixture.get("problem"), ChecklistContract.Problem.class);
    try (var factory = Validation.buildDefaultValidatorFactory()) {
      var validator = factory.getValidator();
      assertEquals(java.util.Set.of(), validator.validate(body));
      assertTrue(validator.validate(problem).isEmpty());
      assertFalse(validator.validate(new ChecklistContract.Count(
          ChecklistContract.Intent.ADVICE_REQUESTED, 0)).isEmpty());
      assertFalse(validator.validate(new ChecklistContract.Count(
          ChecklistContract.Intent.CUSTOMER_SET, null)).isEmpty());
      assertFalse(validator.validate(mapper.treeToValue(
          fixture.withObject("/body").put("schemaVersion",2), ChecklistContract.Body.class)).isEmpty());
    }
    var item = body.checklists().getFirst();
    assertEquals(body.objects().getFirst().id(), item.objectId());
    assertEquals(problem.itemKey(), item.itemKey());
    assertEquals(body.serviceApplications().getFirst().applicationId(), item.sources().getFirst().applicationId());
    assertEquals(8, item.overrides().imageCount().value());
  }
}
