package com.ondemandmonitoring.audit.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.auth.service.impl.AdminAccountServiceImpl;
import com.ondemandmonitoring.auth.service.SocialAuthService;
import com.ondemandmonitoring.auth.dto.request.SocialSyncRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import com.ondemandmonitoring.checklist.service.impl.ChecklistServiceImpl;
import com.ondemandmonitoring.finance.service.impl.PaymentService;
import com.ondemandmonitoring.flightpermit.domain.FlightPermit;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.media.service.impl.MediaValidationServiceImpl;
import com.ondemandmonitoring.mission.service.impl.ChecklistEvidencePolicy;
import com.ondemandmonitoring.mission.service.impl.MissionChecklistAssignmentServiceImpl;
import com.ondemandmonitoring.mission.service.impl.MissionResultService;
import com.ondemandmonitoring.order.service.impl.OrderService;
import com.ondemandmonitoring.pricing.service.ServiceDefaultPriceService;
import com.ondemandmonitoring.pricing.service.ServicePriceResolver;
import com.ondemandmonitoring.service.domain.Service;
import com.ondemandmonitoring.user.service.impl.UserManagementServiceImpl;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class AuditInvocationSnapshotTest {

    private final AuditInvocationSnapshot snapshots = new AuditInvocationSnapshot(new ObjectMapper());

    @Test
    void googleSyncAuditLeavesResponseUntouchedForSpringJsonWriter() throws Exception {
        var method = SocialAuthService.class.getMethod("sync", SocialSyncRequest.class, HttpServletResponse.class);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var request = new SocialSyncRequest();
        request.setCode("one-time-google-code");
        @com.fasterxml.jackson.annotation.JsonPropertyOrder("writer")
        class ResponseWrapper extends HttpServletResponseWrapper {
            boolean writerOpened;
            ResponseWrapper(HttpServletResponse delegate) { super(delegate); }
            @Override
            public java.io.PrintWriter getWriter() throws java.io.IOException {
                writerOpened = true;
                return super.getWriter();
            }
        }
        var wrapper = new ResponseWrapper(response);
        Object[] args = {request, wrapper};
        assertThat(snapshots.isCriticalBusinessMutation(SocialAuthService.class, method)).isTrue();
        var snapshot = snapshots.request(SocialAuthService.class, method, args);
        snapshots.entityId(SocialAuthService.class, method, args, null);
        assertThat(wrapper.writerOpened).isFalse();
        assertThat(snapshot.toString()).doesNotContain(request.getCode());
    }

    @Test
    void cyclicPermitAndMissionUseExistingFallbackBeforeJacksonTraversal() throws Exception {
        var mapper = org.mockito.Mockito.mock(ObjectMapper.class);
        var audit = new AuditInvocationSnapshot(mapper);
        var mission = new Mission();
        var permit = FlightPermit.pendingFor(mission);
        var method = FlightPermit.class.getMethod("pendingFor", Mission.class);
        for (Object entity : java.util.List.of(mission, permit)) {
            var result = audit.result(FlightPermit.class, method, entity, java.util.List.of());
            assertThat(result.get("output")).isEqualTo(java.util.Map.of(
                    "type", entity.getClass().getSimpleName(), "snapshot", "unavailable"));
            assertThat(audit.entityId(FlightPermit.class, method, new Object[0], entity)).isEqualTo("-");
        }
        org.mockito.Mockito.verifyNoInteractions(mapper);
    }

    @Test
    void includesHighImpactBusinessChanges() {
        assertThat(isAudited(PaymentService.class, "processVnPayWebhook")).isTrue();
        assertThat(isAudited(PaymentService.class, "createDeposit")).isTrue();
        assertThat(isAudited(OrderService.class, "createOrder")).isTrue();
        assertThat(isAudited(MissionResultService.class, "approve")).isTrue();
        assertThat(isAudited(MissionChecklistAssignmentServiceImpl.class, "replace")).isTrue();
        assertThat(isAudited(AdminAccountServiceImpl.class, "create")).isTrue();
        assertThat(isAudited(ChecklistServiceImpl.class, "create")).isTrue();
    }

    @Test
    void auditsInternalInspectionWorkflowAtItsOuterMutationBoundary() {
        var internal = com.ondemandmonitoring.mission.inspection.service.impl.InternalInspectionMissionService.class;
        var corrections = com.ondemandmonitoring.mission.inspection.service.impl.InspectionCorrectionService.class;
        assertThat(isAudited(internal, "create")).isTrue();
        assertThat(isAudited(internal, "finalizePlan")).isTrue();
        assertThat(isAudited(corrections, "request")).isTrue();
        assertThat(isAudited(corrections, "resubmit")).isTrue();
        assertThat(isAudited(corrections, "resolve")).isTrue();
        assertThat(isAudited(corrections, "returnToStaff")).isTrue();
        assertThat(isAudited(corrections, "list")).isFalse();
    }

    @Test
    void ignoresRoutineStatusChangesAndMediaProcessing() {
        assertThat(isAudited(UserManagementServiceImpl.class, "updateStatus")).isFalse();
        assertThat(isAudited(MediaValidationServiceImpl.class, "processObjectCreated")).isFalse();
    }

    @Test
    void doesNotAuditReadOnlyPricingResolverAsAMutation() {
        assertThat(isAudited(ServicePriceResolver.class, "resolve", Service.class)).isFalse();
        assertThat(isAudited(ChecklistEvidencePolicy.class, "attachable")).isFalse();
    }

    @Test
    void ignoresTechnicalDefaultPriceRefreshes() {
        assertThat(isAudited(ServiceDefaultPriceService.class, "refresh")).isFalse();
    }

    private boolean isAudited(Class<?> serviceType, String methodName) {
        Method method = Arrays.stream(serviceType.getMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No method " + serviceType.getSimpleName() + "." + methodName));
        return snapshots.isCriticalBusinessMutation(serviceType, method);
    }

    private boolean isAudited(Class<?> serviceType, String methodName, Class<?>... parameterTypes) {
        try {
            return snapshots.isCriticalBusinessMutation(serviceType, serviceType.getMethod(methodName, parameterTypes));
        } catch (NoSuchMethodException failure) {
            throw new AssertionError("No method " + serviceType.getSimpleName() + "." + methodName, failure);
        }
    }
}
