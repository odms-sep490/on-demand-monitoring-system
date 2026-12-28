package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.dto.request.OrderCustomerUpdateRequest;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
@ConditionalOnExpression(
    "${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false}")
public class OrderScopeService {
  private final ScopeRepository scopes;
  private final AuthenticatedUserResolver actor;
  private final MonitoringAreaService areas;

  public UUID current(String order) {
    return scopes.head(order);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void checklistResubmitted(String order) {
    var current = current(order);
    if (current != null)
      scopes.submitted(order, current, actor.getCurrentUserId(), "CHECKLIST", null, null, null);
  }

  static MonitoringAreaService.Result withWarning(
      MonitoringAreaService.Result region, String warning) {
    if (warning == null || warning.isBlank()) return region;
    return new MonitoringAreaService.Result(
        "WARNING",
        region.areaM2(),
        region.operatingAreaName(),
        region.representativePoint(),
        List.of(warning),
        region.errors(),
        region.outside());
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void updated(
      String order,
      OrderCustomerUpdateRequest update,
      boolean resubmitted,
      boolean locationRequested,
      String warning) {
    var current = current(order);
    if (current == null) return;
    boolean area =
        update != null
            && (update.coverageArea() != null
                || update.address() != null
                || update.radiusM() != null);
    if (!area && !resubmitted) return;
    var user = actor.getCurrentUserId();
    String reason = area ? "LOCATION" : "ADDITIONAL_INFORMATION";
    if (area) {
      require(!resubmitted || locationRequested, "Chỉ được sửa phần đã yêu cầu.");
      if (!current.equals(update.baseScopeRevisionId()))
        throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
      var old = scopes.read(order, current);
      var previous = old.body();
      require(!previous.v2(),"Chưa hỗ trợ sửa vị trí của đơn nhiều dịch vụ qua luồng cũ.");
      var a = previous.area();
      var next = update.coverageArea() == null ? a.coverageArea() : update.coverageArea();
      var polygon = MonitoringAreaService.parse(next);
      boolean changed = !polygon.equalsNorm(MonitoringAreaService.parse(a.coverageArea()));
      var region = areas.checkRegion(polygon);
      region.warning();
      var boundary =
          new Area(
              changed ? next : a.coverageArea(),
              changed ? Shape.POLYGON : a.coverageAreaShape(),
              changed ? null : a.coverageAreaCenter(),
              changed ? 0 : a.radiusM(),
              update.address() == null ? a.address() : update.address().strip());
      var body =
          new Body(
              Step.READY,
              previous.catalogVersion(),
              boundary,
              previous.objects(),
              previous.reasons());
      var origins = new HashMap<UUID, DraftGeometry.Origin>();
      for (var zone : old.report().zones())
        if (zone.origin() != null) origins.put(zone.id(), zone.origin());
      var frozen = old.catalog();
      var config =
          new ObjectCatalog(
              frozen.version(),
              frozen.types(),
              frozen.fields(),
              List.of(),
              List.of(),
              frozen.settings());
      var report = DraftGeometry.inspect(body, config, origins, null, null, 0);
      require(
          report.zones().stream().allMatch(z -> z.status().equals("INSIDE")),
          "Khu vực mới phải chứa đối tượng đã gửi.");
      current =
          scopes.append(
              order, user, reason, old, body, frozen, withWarning(region, warning), report);
    }
    scopes.submitted(order, current, user, reason, null, null, null);
  }
}
