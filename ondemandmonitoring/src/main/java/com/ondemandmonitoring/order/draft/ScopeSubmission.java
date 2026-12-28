package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.dto.request.OrderCreateRequest;
import com.ondemandmonitoring.order.dto.response.OrderCreateResponse;
import com.ondemandmonitoring.order.service.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
public class ScopeSubmission {
  private final IOrderService orders;
  private final OrderDraftService drafts;
  private final OrderDraftRepository repository;
  private final ObjectCatalogService catalog;
  private final ScopeRepository scopes;
  private final AuthenticatedUserResolver actor;
  private final MonitoringAreaService areas;

  @Transactional
  public OrderCreateResponse submit(UUID id, long version, UUID key, OrderCreateRequest request) {
    var user = actor.getCurrentUserId();
    String hash = ScopeRepository.digest(List.of(id, version, request));
    scopes.lock(id, user);
    String prior = scopes.replay(id, user, key, hash);
    if (prior != null) return orders.getOrderById(prior);
    var draft = drafts.get(id);
    if (version != draft.version()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    var body = draft.body();
    require(
        !body.v2() && body.step() == Step.READY
            && body.objects().size() == 1
            && request.getServiceId() != null
            && !request.getServiceId().isBlank(),
        "Chỉ gửi được một đối tượng và một dịch vụ.");
    var polygon = MonitoringAreaService.parse(body.area().coverageArea());
    require(
        polygon.equalsExact(MonitoringAreaService.parse(request.getCoverageArea())),
        "Khu vực khác bản nháp. Vui lòng tải lại.");
    // Reuse READY validation and the catalog lock. All writes roll back with the order.
    body = drafts.save(new Save(id, version, body)).body();
    var report =
        DraftGeometry.inspect(body, catalog.catalog(), repository.origins(id), null, null, 0);
    var assessment = areas.checkRegion(polygon);
    var selection = catalog.selection();
    require(body.area().address().strip().equals(request.getAddress()), "Địa chỉ khác bản nháp.");
    var created = orders.createOrder(request);
    var order = created.getId();
    var revision =
        scopes.append(
            order,
            user,
            "CREATED",
            null,
            body,
            selection,
            OrderScopeService.withWarning(assessment, created.getMonitoringAreaWarning()),
            report);
    scopes.submitted(order, revision, user, "CREATED", id, key, hash);
    created.setScopeRevisionId(revision);
    com.ondemandmonitoring.order.objectservice.OrderServiceReader.single(created);
    return created;
  }
}
