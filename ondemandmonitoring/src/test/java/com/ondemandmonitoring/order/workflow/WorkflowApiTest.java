package com.ondemandmonitoring.order.workflow;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Action.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WorkflowApiTest {
    @Test void timelineReturnsOnlyThePublishedProjection() throws Exception {
        var service = org.mockito.Mockito.mock(OrderWorkflowService.class);
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("workflow",service);
        var scope = UUID.randomUUID();
        org.mockito.Mockito.when(service.history("o",5L)).thenReturn(java.util.List.of(
                new WorkflowHistory.Entry(4,"RESPOND","INITIAL_REVIEW","UNDER_REVIEW",
                        java.time.Instant.EPOCH,scope,2)));
        MockMvcBuilders.standaloneSetup(new WorkflowApi(factory.getBeanProvider(OrderWorkflowService.class)))
                .addFilters(new WorkflowCorrelationFilter()).build()
                .perform(get("/api/orders/o/workflow-events").param("before","5"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.data[0].length()").value(7))
                .andExpect(jsonPath("$.data[0].scopeRevisionId").value(scope.toString()))
                .andExpect(jsonPath("$.data[0].checklistRevision").value(2))
                .andExpect(jsonPath("$.data[0].internalNote").doesNotExist())
                .andExpect(jsonPath("$.data[0].actorId").doesNotExist());
    }

    @Test void capabilityIsMinimalAndDoesNotExposeEnvironmentOrEnableSubmission() throws Exception {
        var provider = new DefaultListableBeanFactory().getBeanProvider(OrderWorkflowService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new WorkflowApi(provider))
                .addFilters(new WorkflowCorrelationFilter()).build();
        String id = UUID.randomUUID().toString();
        mvc.perform(get("/api/orders/capabilities").header("X-Correlation-ID",id))
                .andExpect(status().isOk()).andExpect(header().string("X-Correlation-ID",id))
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data.contractVersion").value(1))
                .andExpect(jsonPath("$.data.workflowRead").value(false))
                .andExpect(jsonPath("$.data.submit").value(false));
    }

    @Test void replacesUntrustedCorrelationAndLeavesLegacyUntouched() throws Exception {
        var filter = new WorkflowCorrelationFilter();
        var request = new MockHttpServletRequest("GET","/api/orders/o/allowed-actions");
        request.addHeader("X-Correlation-ID","bad value");
        var response = new MockHttpServletResponse();
        filter.doFilter(request,response,(req,res)->assertEquals(WorkflowCorrelationFilter.current().toString(),
                response.getHeader("X-Correlation-ID")));
        UUID.fromString(response.getHeader("X-Correlation-ID"));
        assertTrue(filter.shouldNotFilter(new MockHttpServletRequest("GET","/api/orders/mine")));
    }

    @Test void dependenciesFailClosed() {
        var env = new MockEnvironment();
        for (String name : new String[]{"odms.order-v2.enabled","odms.order-v2.review-enabled",
                "odms.object-checklists.enabled","odms.object-checklists.review-enabled",
                "odms.object-services.read-enabled","odms.object-services.review-enabled",
                "odms.order-v2.survey-enabled","odms.order-v2.report-enabled","odms.order-v2.proposal-enabled",
                "odms.order-v2.readiness-enabled"}) env.setProperty(name,"true");
        assertFalse(new WorkflowFeatures(env).read);
        env.setProperty("odms.objects.scope-read-enabled","true");
        var flags = new WorkflowFeatures(env);
        assertTrue(flags.read);
        assertTrue(flags.allows(COMPLETE_INITIAL));
        for (var action : new OrderWorkflow.Action[]{CLAIM, WAIVE_SURVEY, REUSE_SURVEY, REQUIRE_SURVEY,
                COMPLETE_REVIEW, SEND_PROPOSAL, REQUEST_INFO}) assertFalse(flags.allows(action));
        env.setProperty("odms.order-v2.appointment-enabled","true");
        env.setProperty("odms.order-v2.confirmation-enabled","true");
        assertTrue(new WorkflowFeatures(env).allows(COMPLETE_SURVEY));
        env.setProperty("odms.object-checklists.snapshot-sandbox","true");
        assertFalse(new WorkflowFeatures(env).read);
    }
}
