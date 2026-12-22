package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ChecklistPreviewControllerTest {
  @Test void previewOnlyIncludesTheSelectedObject() {
    var drafts=mock(OrderDraftService.class);
    var services=mock(DraftServices.class);
    var engine=mock(ChecklistPreview.class);
    var api=new ChecklistPreviewController(drafts,services,engine);
    var id=UUID.randomUUID();
    var object=UUID.randomUUID();
    var other=UUID.randomUUID();
    var app=new com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application(
        UUID.randomUUID(),object,com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Source.CATALOG,
        UUID.randomUUID(),null,"","","","","",List.of(),true,true,List.of(),List.of());
    var body=new OrderDraft.Body(OrderDraft.Step.SERVICES,1,null,List.of(
      new OrderDraft.Item(object,"BUILDING","A","",OrderDraft.Shape.POLYGON,Map.of(),Map.of()),
      new OrderDraft.Item(other,"SPORTS","B","",OrderDraft.Shape.POLYGON,Map.of(),Map.of())),
      Map.of(),2,1L,List.of(app),List.of(),List.of());
    var saved=new OrderDraft(id,3,null,null,body);
    when(drafts.get(id)).thenReturn(saved);
    var request=new ChecklistPreview.Request(3,List.of());
    assertThrows(ApiException.class,()->api.forObject(id,other,request));
    verifyNoInteractions(services,engine);
    api.forObject(id,object,request);
    verify(services).validatedCatalog(argThat(b->b.objects().size()==1 && b.objects().getFirst().id().equals(object)),eq(saved));
    verify(engine).load(argThat(b->b.serviceApplications().equals(List.of(app))),eq(List.of()));
    for (var kind:Kind.values()) {
      var valid=new Target(Level.SERVICE,object,app.applicationId(),null,null,null);
      for(var target:List.of(valid,new Target(Level.ORDER,null,null,null,null,null),
          new Target(Level.SERVICE,other,app.applicationId(),null,null,null),
          new Target(Level.SERVICE,object,UUID.randomUUID(),null,null,null))) {
        var extra=new Request(UUID.randomUUID(),kind,"Windows","Check the upper windows",null,
            Priority.NORMAL,2,null,null,List.of(),List.of(target),"Second floor");
        var preview=new ChecklistPreview.Request(3,List.of(),List.of(extra));
        if(target.equals(valid)) assertDoesNotThrow(()->api.forObject(id,object,preview));
        else assertThrows(ApiException.class,()->api.forObject(id,object,preview));
      }
    }
  }

  @Test void siteValidatesRequiredAccessAndPermitDates() {
    var today=java.time.LocalDate.now();
    var site=new OrderPreflight.Site("","OTHER","",9,"",null,"",false,
        com.ondemandmonitoring.order.enums.OrderPermitStatus.HAVE_PERMIT,"",today);
    var d=new OrderPreflight.Details(today,today.plusDays(1),false,null,"A","0900000000","OWNER",false,
        java.time.LocalTime.of(7,0),java.time.LocalTime.of(8,0),site);
    assertEquals(List.of("flightPurpose","accessNotes","relationship","authorized"),
        OrderPreflight.errors(d,today,false,false));
    var cleaned = d.customerDetails().site();
    assertNull(cleaned.altitudeM());
    assertNull(cleaned.permitNumber());
    assertNull(cleaned.permitExpiresOn());
    assertNull(cleaned.permitStatus());
    assertEquals(site.flightPurpose(), cleaned.flightPurpose());
  }

  @Test void legacyCreateIgnoresOperationalFields() throws Exception {
    var request = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
        """
        {"altitudeM":100,"permitStatus":"HAVE_PERMIT","permitNumber":"old",
         "permitExpiresOn":"2027-01-01","permitDocuments":[],"accessNotes":"Gate"}
        """, com.ondemandmonitoring.order.dto.request.OrderCreateRequest.class);
    assertEquals("Gate",request.getAccessNotes());
    assertNull(request.getAltitudeM());
    assertNull(request.getPermitStatus());
    assertNull(request.getPermitNumber());
    assertNull(request.getPermitDocuments());
    assertNull(request.getPermitExpiresOn());
  }

  @Test void rejectsStaleAndRevalidatesSavedScopeBeforeReadingRules() {
    UUID id=UUID.randomUUID();
    var drafts=mock(OrderDraftService.class);
    var services=mock(DraftServices.class);
    var engine=mock(ChecklistPreview.class);
    var api=new ChecklistPreviewController(drafts,services,engine);
    var body=new OrderDraft.Body(OrderDraft.Step.SERVICES_READY,1,null,List.of(),Map.of(),2,1L,
        List.of(),List.of(),List.of());
    var saved=new OrderDraft(id,3,null,null,body);
    when(drafts.get(id)).thenReturn(saved);
    assertThrows(ApiException.class,()->api.preview(id,new ChecklistPreview.Request(2,List.of())));
    verifyNoInteractions(services,engine);
    var result=new ChecklistPreview.Result(List.of(),List.of(),List.of());
    when(engine.load(body,List.of())).thenReturn(result);
    assertSame(result,api.preview(id,new ChecklistPreview.Request(3,List.of())).getData());
    var order=inOrder(services,engine);
    order.verify(services).validatedCatalog(body,saved);
    order.verify(engine).load(body,List.of());
  }
}
