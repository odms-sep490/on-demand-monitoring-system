package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ObjectServicePolicyTest {
  @Test
  void flagsFailClosed() {
    var env = new MockEnvironment();
    var off = new ObjectServiceFeatures.Flags(false, false, false, false, false);
    assertEquals(off, new ObjectServiceFeatures(env).features().getData());
    for (String name : List.of("admin", "draft", "read", "review"))
      env.setProperty("odms.object-services." + name + "-enabled", "true");
    assertEquals(off, new ObjectServiceFeatures(env).features().getData());
    env.setProperty("odms.objects.wizard-enabled", "true");
    env.setProperty("odms.objects.admin-enabled", "true");
    assertEquals(new ObjectServiceFeatures.Flags(true, true, true, true, false),
        new ObjectServiceFeatures(env).features().getData());
    env.setProperty("odms.object-services.submit-enabled", "true");
    assertThrows(IllegalStateException.class, () -> new ObjectServiceFeatures(env));
  }

  @Test
  void contract() throws Exception {
    var mapper = new ObjectMapper();
    var json = mapper.readTree(getClass().getResourceAsStream("/object-services/draft-v2.json"));
    var draft = mapper.treeToValue(json, ObjectServiceContract.DraftV2.class);
    assertEquals(json, mapper.readTree(mapper.writeValueAsBytes(draft)));
    var item = (com.fasterxml.jackson.databind.node.ObjectNode) json.at("/serviceApplications/0");
    item.put("customRequestId", UUID.randomUUID().toString());
    assertThrows(Exception.class, () -> mapper.treeToValue(json, ObjectServiceContract.DraftV2.class));
  }

  @Test
  void thresholdsAndReducedLimits() {
    var limits = new Limits(5, 50, 3, 10, 80);
    assertEquals(List.of(1, 2, 4, 8, 40), List.of(1, 3, 5, 10, 50).stream().map(limits::warnAt).toList());
    assertTrue(limits.allows(7, 6, 5, false));
    assertFalse(limits.allows(7, 6, 5, true));
    assertFalse(limits.allows(6, 7, 5, false));
    assertThrows(IllegalArgumentException.class, () -> new Limits(2, 50, 3, 10, 80));
    assertThrows(IllegalArgumentException.class, () -> new Limits(5, 20, 3, 10, 80).validateForActivation(21));
    assertThrows(IllegalArgumentException.class, () -> new Limits(5, 100, 3, 10, 80).validateForActivation(20));
    assertEquals(6, blockers(" ", "", "", "", false, false, false, false).size());
  }

  @Test
  void aSharedRequestCountsOnceButUsesTwoSlots() {
    var limits = new Limits(5, 50, 3, 1, 80);
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), request = UUID.randomUUID();
    var ids = Set.of(a, b);
    var empty = Usage.of(ids, List.of());
    var shared = Usage.of(ids, List.of(custom(a, request), custom(b, request)));
    assertEquals(2, shared.total());
    assertEquals(1, shared.distinctCustom());
    assertTrue(limits.accepts(empty, shared, true));
    assertTrue(limits.accepts(empty, empty, false));
    assertFalse(limits.accepts(empty, empty, true));
    assertFalse(limits.accepts(shared, Usage.of(ids,
        List.of(custom(a, request), custom(b, UUID.randomUUID()))), false));
  }

  private ObjectServiceContract.Application custom(UUID object, UUID request) {
    return new ObjectServiceContract.Application(UUID.randomUUID(), object,
        ObjectServiceContract.Source.CUSTOM, null, request, "", "", "", "", "",
        List.of(), true, true, List.of(), List.of());
  }

  @Test
  void precedenceAndSymmetry() {
    UUID a = UUID.fromString("00000000-0000-4000-8000-000000000001");
    UUID b = UUID.fromString("ffffffff-0000-4000-8000-000000000002");
    var pair = new Pair(b, a);
    assertEquals(a, pair.a());
    assertThrows(IllegalArgumentException.class, () -> new Pair(a, a));
    var settings = new Settings(1, a, new Limits(5, 50, 3, 10, 80), true, true, true, true, true);
    var rule = new Rule(Action.REQUIRE_REASON, "Lý do", "Reason", true);
    var active = new Profile(a,"A","1","a","a","a","a",true,true,1,Set.of());
    var disabled = new Profile(b,"B","2","b","b","b","b",true,false,1,Set.of());
    var catalog = new Catalog(settings, List.of(disabled, active),
        Map.of("OTHER", Map.of(b, new Link(Compatibility.RECOMMENDED,1,"","","","",1))),
        Map.of(pair,rule));
    assertEquals(rule, catalog.exception(a,b).orElseThrow());
    assertEquals(rule, catalog.exception(b,a).orElseThrow());
    assertEquals(Compatibility.RECOMMENDED, catalog.options("NEW").getFirst().compatibility());
    var missing = catalog.options("OTHER").getFirst();
    assertFalse(missing.configured());
    assertEquals(Issue.REASON_REQUIRED, missing.check(" ").orElseThrow());
    assertTrue(missing.check("1234567890").isEmpty());
    assertEquals(Issue.SERVICE_INACTIVE, catalog.options("OTHER").getLast().check("").orElseThrow());
    assertEquals(Issue.UNSUPPORTED, new Option(active, Compatibility.NOT_SUPPORTED, true, 1)
        .check("1234567890").orElseThrow());
  }
}
