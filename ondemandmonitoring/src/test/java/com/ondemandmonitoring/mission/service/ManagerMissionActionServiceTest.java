package com.ondemandmonitoring.mission.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ondemandmonitoring.delivery.domain.*;
import com.ondemandmonitoring.delivery.enums.*;
import com.ondemandmonitoring.delivery.repository.ResultRevisionCaseItemRepository;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.dto.response.ManagerMissionActionResponse.Kind;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection;
import com.ondemandmonitoring.mission.inspection.repository.InspectionCorrectionRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.mission.service.impl.ManagerMissionActionService;
import com.ondemandmonitoring.order.domain.Order;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class ManagerMissionActionServiceTest {
  final ResultRevisionCaseItemRepository items = mock(ResultRevisionCaseItemRepository.class);
  final InspectionCorrectionRepository corrections = mock(InspectionCorrectionRepository.class);
  final MissionRepository missions = mock(MissionRepository.class);
  final ManagerMissionActionService service = new ManagerMissionActionService(items, corrections, missions);
  Mission mission(String id, MissionStatus status) {
    var mission = new Mission(); mission.setId(id); mission.setMissionCode("MS-" + id); mission.setStatus(status);
    var order = new Order(); order.setId("order"); mission.setOrder(order); return mission;
  }
  ResultRevisionCaseItem revision(Mission source) {
    var revision = new ResultRevisionCase(); revision.setId("case"); revision.setOrder(source.getOrder()); revision.setOpenedAt(Instant.parse("2026-11-29T00:00:00Z"));
    var item = new ResultRevisionCaseItem(); item.setResultRevisionCase(revision); item.setSourceMissionId(source.getId()); return item;
  }
  @Test void customerFeedbackCreatesAnActionOnTheCompletedSourceMissionAndAggregatesItems() {
    var source = mission("source", MissionStatus.COMPLETED); var first = revision(source); var second = revision(source);
    when(items.findByResultRevisionCaseActiveTrueAndStatusInOrderByUpdatedAtDesc(any())).thenReturn(List.of(first, second));
    when(missions.findAllById(any())).thenReturn(List.of(source));
    var result = service.list(); assertThat(result).hasSize(1);
    assertThat(result.getFirst().kind()).isEqualTo(Kind.CUSTOMER_REVISION);
    assertThat(result.getFirst().missionId()).isEqualTo("source");
    assertThat(result.getFirst().revisionCaseId()).isEqualTo("case");
  }
  @Test void customerReworkDraftHasItsOwnPlanningActionAndStopsAfterFinalization() {
    var source = mission("source", MissionStatus.COMPLETED); var child = mission("child", MissionStatus.PLANNING);
    var item = revision(source); item.setStrategy(ResultRevisionStrategy.REWORK); item.setAssignedReworkMissionId("child");
    when(items.findByResultRevisionCaseActiveTrueAndStatusInOrderByUpdatedAtDesc(any())).thenReturn(List.of(item));
    when(missions.findAllById(any())).thenReturn(List.of(source,child));
    assertThat(service.list().getFirst().missionId()).isEqualTo("child");
    assertThat(service.list().getFirst().kind()).isEqualTo(Kind.REWORK_PLANNING);
    child.setStatus(MissionStatus.PENDING_CONFIRMATION); assertThat(service.list()).isEmpty();
  }
  @Test void inspectorFlightDraftAppearsUntilPlanningIsCompleteAndCanBeRestoredAfterFailure() {
    var source=mission("source",MissionStatus.IN_PROGRESS); var child=mission("child",MissionStatus.PLANNING);
    var correction=new InspectionCorrection(); correction.setId("correction"); correction.setMission(source); correction.setSupplementalMission(child);
    when(corrections.findByStatusAndMode(any(),any())).thenReturn(List.of(correction));
    var action=service.list().getFirst(); assertThat(action.kind()).isEqualTo(Kind.INSPECTION_FLIGHT_PLANNING);
    assertThat(action.correctionId()).isEqualTo("correction"); assertThat(action.sourceMissionId()).isEqualTo("source");
    child.setStatus(MissionStatus.READY); assertThat(service.list()).isEmpty();
    child.setStatus(MissionStatus.FAILED); assertThat(service.list().getFirst().missionId()).isEqualTo("source");
  }
  @Test void cancelledOrdersDoNotLeaveActionableWork() {
    var source=mission("source",MissionStatus.COMPLETED); var item=revision(source);
    source.getOrder().setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.CANCELLED);
    when(items.findByResultRevisionCaseActiveTrueAndStatusInOrderByUpdatedAtDesc(any())).thenReturn(List.of(item));
    when(missions.findAllById(any())).thenReturn(List.of(source));
    var correction=new InspectionCorrection(); correction.setMission(source);
    when(corrections.findByStatusAndMode(any(),any())).thenReturn(List.of(correction));
    assertThat(service.list()).isEmpty();
  }
  @Test void closedCasesAndMissingMissionReferencesDoNotCreateDanglingActions() {
    var source=mission("source",MissionStatus.COMPLETED);var item=revision(source);item.getResultRevisionCase().close(Instant.now());
    when(items.findByResultRevisionCaseActiveTrueAndStatusInOrderByUpdatedAtDesc(any())).thenReturn(List.of(item));
    when(missions.findAllById(any())).thenReturn(List.of(source));assertThat(service.list()).isEmpty();
    when(missions.findAllById(any())).thenReturn(List.of());assertThat(service.list()).isEmpty();
  }
}
