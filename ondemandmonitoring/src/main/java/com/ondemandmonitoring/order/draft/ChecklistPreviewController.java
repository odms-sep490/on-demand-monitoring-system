package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name={"odms.objects.wizard-enabled","odms.object-services.read-enabled",
    "odms.object-checklists.enabled"},havingValue="true")
public class ChecklistPreviewController {
  private final OrderDraftService drafts;
  private final DraftServices services;
  private final ChecklistPreview preview;

  // Preview one saved object before the other objects have a service. Submission still
  // validates the complete scope and all choices through the existing V3 endpoint.
  @PostMapping("/api/order-drafts/{id}/objects/{objectId}/checklists/preview")
  @PreAuthorize("hasRole('CUSTOMER')")
  @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
  public ApiResponse<ChecklistPreview.Result> forObject(@PathVariable UUID id,@PathVariable UUID objectId,
      @Valid @RequestBody ChecklistPreview.Request request) {
    var saved=drafts.get(id);
    if(saved.version()!=request.version() || !saved.body().v2())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var body=saved.body();
    var items=body.objects().stream().filter(o->o.id().equals(objectId)).toList();
    var apps=body.serviceApplications().stream().filter(a->a.objectId().equals(objectId)).toList();
    if(items.size()!=1 || apps.size()!=1 || request.choices().stream()
        .anyMatch(c->!apps.getFirst().applicationId().equals(c.applicationId())))
      throw new ApiException(ErrorCode.INVALID_REQUEST);
    var custom=body.customServiceRequests().stream()
        .filter(r->r.requestId().equals(apps.getFirst().customRequestId())).toList();
    var scope=new OrderDraft.Body(OrderDraft.Step.SERVICES_READY,body.catalogVersion(),body.area(),
        items,Map.of(),2,body.serviceConfigVersion(),apps,custom,List.of());
    services.validatedCatalog(scope,saved);
    var result=preview.load(scope,request.choices());
    if(request.requests()!=null) {
      for(var original:request.requests()) {
        if(original.targets().size()!=1) throw new ApiException(ErrorCode.INVALID_REQUEST);
        var target=original.targets().getFirst();
        if(target.level()!=ChecklistRequests.Level.SERVICE || !objectId.equals(target.objectId())
            || !apps.getFirst().applicationId().equals(target.applicationId()))
          throw new ApiException(ErrorCode.INVALID_REQUEST);
      }
      ChecklistRequests.validate(scope,result,request.requests());
    }
    return ApiResponse.ok(result);
  }

  @PostMapping("/api/order-drafts/{id}/checklists/preview")
  @PreAuthorize("hasRole('CUSTOMER')")
  @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
  public ApiResponse<ChecklistPreview.Result> preview(@PathVariable UUID id,
      @Valid @RequestBody ChecklistPreview.Request request) {
    var saved=drafts.get(id);
    var body=saved.body();
    if (saved.version()!=request.version() || !body.v2())
      throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    services.validatedCatalog(body,saved);
    var result=preview.load(body,request.choices());
    if(request.requests()!=null) ChecklistRequests.validate(body,result,request.requests());
    return ApiResponse.ok(result);
  }
}
