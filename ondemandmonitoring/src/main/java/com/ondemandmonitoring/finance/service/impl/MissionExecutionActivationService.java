package com.ondemandmonitoring.finance.service.impl;

import com.ondemandmonitoring.finance.repository.InvoiceRepository;
import com.ondemandmonitoring.common.transaction.AfterCommitTransactions;
import com.ondemandmonitoring.finance.domain.Invoice;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.mission.enums.MissionPurpose;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.service.impl.ExecutionPlanCoverageService;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.finance.service.IMissionExecutionActivationService;
import com.ondemandmonitoring.finance.service.IMissionPaymentEligibilityService;
import com.ondemandmonitoring.mission.service.IMissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class MissionExecutionActivationService implements IMissionExecutionActivationService {
    private final InvoiceRepository invoices;
    private final IMissionPaymentEligibilityService eligibility;
    private final IMissionService missions;
    private final MissionRepository missionRepository;
    private final AfterCommitTransactions afterCommit;

    @Override
    @Transactional
    public void activateIfEligible(String orderId) {
        afterCommit.execute(() -> {
            if (planningInvoice(orderId) != null) missions.createMissionsFromTemplates(orderId);
        }, exception -> log.warn("Mission template generation remains pending for Order {} and will be retried", orderId, exception));
        afterCommit.execute(() -> {
            var invoice = planningInvoice(orderId);
            if (invoice != null && eligibility.isMissionExecutionEligible(invoice))
                missions.transitionToPendingConfirmation(orderId);
        }, exception -> log.warn("Mission activation remains pending for Order {} and will be retried", orderId, exception));
    }

    /** Re-read committed state: completed and already activated work must never be reopened. */
    private Invoice planningInvoice(String orderId) {
        var invoice = invoices.findByOrderId(orderId).orElse(null);
        if (invoice == null || invoice.getOrder() == null) return null;
        var status = invoice.getOrder().getOrderStatus();
        if (status != OrderStatus.APPROVED && status != OrderStatus.IN_PROGRESS) return null;
        var originals = missionRepository.findAllByOrderIdOrderByScheduledStartAtAscIdAsc(orderId).stream()
                .filter(ExecutionPlanCoverageService::effective)
                .filter(mission -> mission.getPurpose() != MissionPurpose.REWORK).toList();
        if (!originals.isEmpty() && originals.stream().noneMatch(mission -> mission.getStatus() == MissionStatus.PLANNING))
            return null;
        return invoice;
    }
}
