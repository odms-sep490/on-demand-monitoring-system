package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.objectservice.ObjectServiceContract.*;
import static com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Exercise the service rules separately from PostGIS and file ownership checks. */
class Phase3SelectionBoundaryTest {
  private final List<OrderDraft.Item> objects = new ArrayList<>();
  private final List<Application> apps = new ArrayList<>();
  private final List<CustomRequest> requests = new ArrayList<>();
  private final List<Profile> profiles = IntStream.range(0, 6).mapToObj(i ->
      new Profile(UUID.randomUUID(), "S"+i, "s"+i, "Dịch vụ "+i, "Service "+i,
          "Mô tả", "Description", true, true, 1, Set.of())).toList();

  private UUID object(String type) {
    UUID id = UUID.randomUUID();
    objects.add(new OrderDraft.Item(id, type, "Site", "", OrderDraft.Shape.POLYGON, Map.of(), Map.of()));
    return id;
  }

  private void add(UUID object, int index, String reason) {
    apps.add(new Application(UUID.randomUUID(), object, Source.CATALOG, profiles.get(index).id(),
        null, reason, "", "", "", "", List.of(), true, true, List.of(), List.of()));
  }

  private void custom(UUID object, int photos, int points) {
    var request = new CustomRequest(UUID.randomUUID(), "Survey "+requests.size(),
        "Inspect the building exterior", "", "",
        IntStream.range(0, photos).mapToObj(i -> UUID.randomUUID()).toList());
    requests.add(request);
    apps.add(new Application(UUID.randomUUID(), object, Source.CUSTOM, null, request.requestId(),
        "", "", "", "", "", List.of(), true, true, IntStream.range(0, points)
            .mapToObj(i -> new FocusPoint(UUID.randomUUID(), 106, 10, "", i)).toList(), List.of()));
  }

  private ValidationResult validate() {
    return validate(Set.of());
  }

  private ValidationResult validate(Set<ServiceDraftValidation.FrozenSelection> retained) {
    var links = new HashMap<String,Map<UUID,Link>>();
    for (var item : objects) {
      var choices = new HashMap<UUID,Link>();
      for (var p : profiles) choices.put(p.id(), new Link(
          item.typeCode().equals("SPORTS") ? Compatibility.REVIEW_REQUIRED : Compatibility.RECOMMENDED,
          1, "", "", "", "", 1));
      links.put(item.typeCode(), choices);
    }
    var settings = new Settings(1, profiles.getFirst().id(), new Limits(5,50,3,10,80),
        true,true,true,true,true);
    var catalog = new Catalog(settings, profiles, links, Map.of());
    var body = new OrderDraft.Body(OrderDraft.Step.SERVICES_READY, 1, null,
        objects, Map.of(), 2, 1L, apps, requests, List.of());
    return ServiceDraftValidation.evaluate(body, null, catalog, new HashMap<>(), Set.of(), retained);
  }

  @Test
  void onlyExistingSelectionsCanKeepMultipleServicesOnAnOldOrder() {
    var id=object("BUILDING");
    add(id,0,"");
    add(id,1,"");
    var retained=Set.of(ServiceDraftValidation.FrozenSelection.of(apps.get(0)),
        ServiceDraftValidation.FrozenSelection.of(apps.get(1)));
    assertFalse(validate().valid());
    assertTrue(validate(retained).valid());
    apps.removeLast();
    add(id,2,"");
    assertFalse(validate(retained).valid());
  }

  private void checkLimit(boolean allowed) {
    var result = validate();
    assertEquals(allowed, result.valid(), result::toString);
    if (!allowed) assertTrue(result.blockingIssues().stream().anyMatch(p -> p.code()==Issue.LIMIT_EXCEEDED));
  }

  @ParameterizedTest
  @ValueSource(ints = {0,1,2,5,6})
  void servicesPerBuilding(int count) {
    var id = object("BUILDING");
    for (int i=0;i<count;i++) add(id,i,"");
    if (count==0) assertEquals(Issue.SERVICE_REQUIRED,validate().blockingIssues().getFirst().code());
    else checkLimit(count==1);
  }

  @ParameterizedTest
  @ValueSource(ints = {39,40,49,50,51})
  void orderWarningCountsApplicationsAcrossBuildings(int count) {
    var targets = IntStream.range(0, count).mapToObj(i -> object("BUILDING")).toList();
    for (int i=0;i<count;i++) add(targets.get(i),0,"");
    checkLimit(count<=50);
    assertEquals(count>=40,validate().warnings().stream().anyMatch(p ->
        p.objectId()==null && p.code()==Issue.LIMIT_WARNING && p.field().equals("serviceApplications")));
  }

  @ParameterizedTest
  @ValueSource(ints = {0,1,3,4})
  void customCannotBeASecondPrimary(int count) {
    var id = object("BUILDING");
    add(id,0,"");
    for (int i=0;i<count;i++) custom(id,0,0);
    checkLimit(count==0);
  }

  @ParameterizedTest
  @ValueSource(ints = {9,10,11})
  void customOnlyNeedsReviewWithoutCatalogSelection(int count) {
    for(int i=0;i<count;i++) custom(object("BUILDING"),0,0);
    checkLimit(count<=10);
    assertEquals(count,validate().managerReviewCount());
  }

  @ParameterizedTest
  @ValueSource(ints = {0,1,5,6})
  void focusPointLimit(int count) {
    custom(object("BUILDING"),3,count);
    checkLimit(count<=5);
  }

  @Test
  void fourthSharedPhotoIsRejected() {
    custom(object("BUILDING"),4,0);
    assertEquals(Issue.INVALID_SOURCE,validate().blockingIssues().getFirst().code());
  }

  @Test
  void coveredPitchRequiresReasonAndManagerReview() {
    var id = object("SPORTS");
    add(id,0,"");
    assertEquals(Issue.REASON_REQUIRED,validate().blockingIssues().getFirst().code());
    apps.clear();
    add(id,0,"Inspect the roof above the playing field");
    var result = validate();
    assertTrue(result.valid(),result::toString);
    assertEquals(1,result.managerReviewCount());
  }
}
