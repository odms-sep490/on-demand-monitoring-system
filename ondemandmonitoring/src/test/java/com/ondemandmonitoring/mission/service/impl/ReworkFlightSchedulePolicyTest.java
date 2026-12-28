package com.ondemandmonitoring.mission.service.impl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.enums.MissionPurpose;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.service.IMissionChecklistMaterializationService;
import java.time.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReworkFlightSchedulePolicyTest {
    final Instant now = Instant.parse("2026-11-29T12:00:00Z");
    final IMissionChecklistMaterializationService materialization = mock(IMissionChecklistMaterializationService.class);
    final MissionPlanningActivationService activation = new MissionPlanningActivationService(materialization,
        mock(MissionStaffAssignmentRepository.class), mock(MissionDeviceAssignmentRepository.class), Clock.fixed(now, ZoneOffset.UTC));

    Mission rework(boolean inspector, Instant start) {
        var mission = new Mission(); mission.setId("mission"); mission.setPurpose(MissionPurpose.REWORK);
        mission.setStatus(MissionStatus.PLANNING); mission.setScheduledStartAt(start);
        mission.setCreatedAt(now.minus(Duration.ofDays(30)));
        if (inspector) mission.setInspectionCorrection(new InspectionCorrection());
        else mission.setResultRevisionCaseId("customer-case");
        return mission;
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void bothOriginsActivateWithoutSevenDayPermitLeadTime(boolean inspector) {
        var mission = rework(inspector, now.plus(Duration.ofDays(2)));
        activation.activate(mission);
        assertThat(mission.getPlanningFinalizedAt()).isEqualTo(now);
        assertThat(mission.getStatus()).isEqualTo(MissionStatus.PENDING_CONFIRMATION);
        verify(materialization).materialize(mission);
    }

    @Test void missingStartStillThrowsInvalidRequest() {
        var mission = rework(false, null);
        assertThatThrownBy(() -> activation.activate(mission)).isInstanceOf(ApiException.class)
            .extracting("errorCode").isEqualTo(ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(materialization);
    }

    @Test void rescheduleAllowsAnyValidFutureWindowWithoutPermitLeadTime() {
        var mission = rework(true, now.plus(Duration.ofDays(7)));
        activation.activate(mission);
        assertThatCode(() -> ReworkFlightSchedulePolicy.requireReschedule(mission, now.plus(Duration.ofDays(1)), now.plus(Duration.ofDays(3))))
            .doesNotThrowAnyException();
        assertThat(mission.getPlanningFinalizedAt()).isEqualTo(now);
    }

    @Test void originalMissionsRetainTheirExistingSchedulingRules() {
        var mission = rework(false, now.plusSeconds(3600)); mission.setPurpose(MissionPurpose.ORIGINAL);
        assertThatCode(() -> activation.activate(mission)).doesNotThrowAnyException();
    }
}
