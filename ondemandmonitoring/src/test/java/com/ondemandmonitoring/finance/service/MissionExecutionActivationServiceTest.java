package com.ondemandmonitoring.finance.service;

import static org.mockito.Mockito.*;

import com.ondemandmonitoring.finance.domain.Invoice;
import com.ondemandmonitoring.finance.repository.InvoiceRepository;
import com.ondemandmonitoring.finance.service.impl.MissionExecutionActivationService;
import com.ondemandmonitoring.mission.service.IMissionService;
import com.ondemandmonitoring.order.domain.Order;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MissionExecutionActivationServiceTest {
    private final InvoiceRepository invoices = mock(InvoiceRepository.class);
    private final IMissionPaymentEligibilityService eligibility = mock(IMissionPaymentEligibilityService.class);
    private final IMissionService missions = mock(IMissionService.class);
    private final com.ondemandmonitoring.mission.repository.MissionRepository missionRepository = mock(com.ondemandmonitoring.mission.repository.MissionRepository.class);
    private final org.springframework.transaction.PlatformTransactionManager manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
    private final MissionExecutionActivationService service = new MissionExecutionActivationService(invoices, eligibility, missions, missionRepository,
            new com.ondemandmonitoring.common.transaction.AfterCommitTransactions(manager));
    @BeforeEach void configureTransactions() {
        when(manager.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
    }

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void activatesMissionsAfterDepositAndAllocationEligibilityCommits() {
        Order order = new Order();
        order.setId("order-1");
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.APPROVED);
        Invoice invoice = new Invoice();
        invoice.setId("invoice-1");
        invoice.setOrder(order);
        when(invoices.findByOrderId("order-1")).thenReturn(Optional.of(invoice));
        when(eligibility.isMissionExecutionEligible(invoice)).thenReturn(true);
        TransactionSynchronizationManager.initSynchronization();

        service.activateIfEligible("order-1");

        verifyNoInteractions(missions);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
        verify(missions).createMissionsFromTemplates("order-1");
        verify(missions).transitionToPendingConfirmation("order-1");
    }

    @Test
    void doesNotActivateWhenDepositOrAllocationIsNotReady() {
        Order order = new Order();
        order.setId("order-1");
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.APPROVED);
        Invoice invoice = new Invoice();
        invoice.setId("invoice-1");
        invoice.setOrder(order);
        when(invoices.findByOrderId("order-1")).thenReturn(Optional.of(invoice));
        when(eligibility.isMissionExecutionEligible(invoice)).thenReturn(false);

        service.activateIfEligible("order-1");

        verify(eligibility).isMissionExecutionEligible(invoice);
        verify(missions).createMissionsFromTemplates("order-1");
        verify(missions, never()).transitionToPendingConfirmation(anyString());
    }

    @Test void completedOrderAndCompletedMissionsNeverReenterActivation() {
        Order order = new Order(); order.setId("order-1");
        Invoice invoice = new Invoice(); invoice.setOrder(order);
        when(invoices.findByOrderId("order-1")).thenReturn(Optional.of(invoice));
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.COMPLETED);
        service.activateIfEligible("order-1");
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.IN_PROGRESS);
        var completed = new com.ondemandmonitoring.mission.domain.Mission();
        completed.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.COMPLETED);
        when(missionRepository.findAllByOrderIdOrderByScheduledStartAtAscIdAsc("order-1")).thenReturn(List.of(completed));
        service.activateIfEligible("order-1");
        verifyNoInteractions(missions,eligibility);
    }
    @Test void eligibilityIsReadAgainAfterCommitInsteadOfUsingAnOldSnapshot() {
        Order order = new Order(); order.setId("order-1"); order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.APPROVED);
        Invoice invoice = new Invoice(); invoice.setOrder(order);
        when(invoices.findByOrderId("order-1")).thenReturn(Optional.of(invoice));
        TransactionSynchronizationManager.initSynchronization();
        service.activateIfEligible("order-1");
        verifyNoInteractions(invoices,missions,eligibility);
        order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.CANCELLED);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verifyNoInteractions(missions,eligibility);
    }

    @Test void anInProgressOrderCanStillActivateItsRemainingPlanningOriginals() {
        Order order = new Order(); order.setId("order-1"); order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.IN_PROGRESS);
        Invoice invoice = new Invoice(); invoice.setOrder(order);
        when(invoices.findByOrderId("order-1")).thenReturn(Optional.of(invoice));
        var completed = new com.ondemandmonitoring.mission.domain.Mission(); completed.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.COMPLETED);
        var planning = new com.ondemandmonitoring.mission.domain.Mission(); planning.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.PLANNING);
        when(missionRepository.findAllByOrderIdOrderByScheduledStartAtAscIdAsc("order-1")).thenReturn(List.of(completed,planning));
        when(eligibility.isMissionExecutionEligible(invoice)).thenReturn(true);
        service.activateIfEligible("order-1");
        verify(missions).createMissionsFromTemplates("order-1");
        verify(missions).transitionToPendingConfirmation("order-1");
    }
    @Test void planningReworkNeverReopensCompletedOriginalMissions() {
        Order order = new Order(); order.setId("order-1"); order.setOrderStatus(com.ondemandmonitoring.order.enums.OrderStatus.IN_PROGRESS);
        Invoice invoice = new Invoice(); invoice.setOrder(order);
        when(invoices.findByOrderId("order-1")).thenReturn(Optional.of(invoice));
        var completed = new com.ondemandmonitoring.mission.domain.Mission(); completed.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.COMPLETED);
        var rework = new com.ondemandmonitoring.mission.domain.Mission(); rework.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.PLANNING);
        rework.setPurpose(com.ondemandmonitoring.mission.enums.MissionPurpose.REWORK);
        when(missionRepository.findAllByOrderIdOrderByScheduledStartAtAscIdAsc("order-1")).thenReturn(List.of(completed,rework));
        service.activateIfEligible("order-1");
        verifyNoInteractions(missions,eligibility);
    }
}
