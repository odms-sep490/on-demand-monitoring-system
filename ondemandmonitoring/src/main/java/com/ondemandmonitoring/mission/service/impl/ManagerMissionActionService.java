package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.delivery.enums.ResultRevisionCaseItemStatus;
import com.ondemandmonitoring.delivery.enums.ResultRevisionStrategy;
import com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.dto.response.ManagerMissionActionResponse;
import com.ondemandmonitoring.mission.dto.response.ManagerMissionActionResponse.Kind;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode;
import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus;
import com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ManagerMissionActionService {
  private final ResultRevisionCaseItemRepository revisionItems;
  private final InspectionCorrectionRepository corrections;
  private final MissionRepository missions;

  @Transactional(readOnly = true)
  public List<ManagerMissionActionResponse> list() {
    var items = revisionItems.findByResultRevisionCaseActiveTrueAndStatusInOrderByUpdatedAtDesc(
        List.of(ResultRevisionCaseItemStatus.NEEDS_TRIAGE, ResultRevisionCaseItemStatus.IN_PROGRESS));
    var ids = new HashSet<String>();
    items.forEach(item -> {
      if (item.getSourceMissionId() != null) ids.add(item.getSourceMissionId());
      if (item.getAssignedReworkMissionId() != null) ids.add(item.getAssignedReworkMissionId());
    });
    var byId = missions.findAllById(ids).stream().collect(Collectors.toMap(Mission::getId, Function.identity()));
    var result = new LinkedHashMap<String, ManagerMissionActionResponse>();
    for (var item : items) {
      var revision = item.getResultRevisionCase();
      var source = byId.get(item.getSourceMissionId());
      if (source == null || !revision.isActive() || revision.getOrder().getOrderStatus() == com.ondemandmonitoring.order.enums.OrderStatus.CANCELLED) continue;
      var child = byId.get(item.getAssignedReworkMissionId());
      boolean rework = item.getStrategy() == ResultRevisionStrategy.REWORK;
      if (rework && !needsPlanning(child)) continue;
      var target = rework && child != null && child.getStatus() == MissionStatus.PLANNING ? child : source;
      var kind = rework ? Kind.REWORK_PLANNING : Kind.CUSTOMER_REVISION;
      var id = "revision:" + revision.getId() + ":" + kind + ":" + target.getId();
      var action = new ManagerMissionActionResponse(id, kind, target.getId(), revision.getOrder().getId(),
          target.getMissionCode(), source.getId(), revision.getId(), null,
          item.getUpdatedAt() != null ? item.getUpdatedAt() : revision.getOpenedAt());
      result.merge(id, action, (a, b) -> a.occurredAt() != null && b.occurredAt() != null && a.occurredAt().isAfter(b.occurredAt()) ? a : b);
    }
    for (var correction : corrections.findByStatusAndMode(InspectionCorrectionStatus.OPEN, InspectionCorrectionMode.SUPPLEMENTAL_FLIGHT)) {
      if (correction.getMission().getOrder().getOrderStatus() == com.ondemandmonitoring.order.enums.OrderStatus.CANCELLED) continue;
      var child = correction.getSupplementalMission();
      if (!needsPlanning(child)) continue;
      var source = correction.getMission();
      var target = child != null && child.getStatus() == MissionStatus.PLANNING ? child : source;
      var id = "inspection:" + correction.getId() + ":" + target.getId();
      result.put(id, new ManagerMissionActionResponse(id, Kind.INSPECTION_FLIGHT_PLANNING,
          target.getId(), source.getOrder().getId(), target.getMissionCode(), source.getId(), null,
          correction.getId(), correction.getUpdatedAt() != null ? correction.getUpdatedAt() : correction.getRequestedAt()));
    }
    return result.values().stream().sorted(Comparator.comparing(ManagerMissionActionResponse::occurredAt,
        Comparator.nullsLast(Comparator.reverseOrder()))).toList();
  }

  private boolean needsPlanning(Mission mission) {
    return mission == null || Set.of(MissionStatus.PLANNING, MissionStatus.FAILED, MissionStatus.CANCELLED).contains(mission.getStatus());
  }
}
