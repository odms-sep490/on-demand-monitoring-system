package com.ondemandmonitoring.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.finance.enums.InvoiceStatus;
import com.ondemandmonitoring.dashboard.repository.ManagerDashboardAnalyticsRepository;
import com.ondemandmonitoring.finance.enums.PaymentStatus;
import com.ondemandmonitoring.finance.enums.PaymentType;
import com.ondemandmonitoring.finance.repository.InvoiceRepository;
import com.ondemandmonitoring.finance.repository.PaymentRepository;
import com.ondemandmonitoring.finance.repository.QuoteRepository;
import com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.order.enums.ChecklistPricingStatus;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.repository.OrderChecklistItemRepository;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.pricing.repository.ChecklistPricingAuditRepository;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

class ManagerDashboardServiceTest {
    OrderRepository orders = mock(OrderRepository.class);
    OrderChecklistItemRepository checklistItems = mock(OrderChecklistItemRepository.class);
    QuoteRepository quotes = mock(QuoteRepository.class);
    InvoiceRepository invoices = mock(InvoiceRepository.class);
    PaymentRepository payments = mock(PaymentRepository.class);
    MissionRepository missions = mock(MissionRepository.class);
    MissionStaffAssignmentRepository staff = mock(MissionStaffAssignmentRepository.class);
    MissionDeviceAssignmentRepository devices = mock(MissionDeviceAssignmentRepository.class);
    ChecklistPricingAuditRepository audits = mock(ChecklistPricingAuditRepository.class);
    ManagerDashboardAnalyticsRepository analytics = mock(ManagerDashboardAnalyticsRepository.class);
    AuthenticatedUserResolver currentUser = mock(AuthenticatedUserResolver.class);
    ManagerDashboardService service;

    @BeforeEach
    void setUp() {
        service = new ManagerDashboardService(orders, checklistItems, quotes, invoices, payments,
                missions, staff, devices, audits, analytics, currentUser);
        when(analytics.totalCurrentQuoteValue(any(), any())).thenReturn(java.math.BigDecimal.ZERO);
        when(analytics.orderStatuses(any(), any())).thenReturn(List.of());
        when(analytics.services(any(), any())).thenReturn(List.of());
        when(analytics.additionalServices(any(), any())).thenReturn(List.of());
        when(analytics.priceAdjustments(any(), any()))
                .thenReturn(new com.ondemandmonitoring.dashboard.dto.ManagerDashboardResponse.PriceAdjustmentSummary(0, 0));
        when(analytics.missionStatuses()).thenReturn(List.of());
        when(analytics.missionTrend(any(), any(), any())).thenReturn(List.of());
        when(missions.findByStatusInAndUpdatedAtGreaterThanEqualAndUpdatedAtLessThanOrderByUpdatedAtDesc(
                anyCollection(), any(), any(), any(Pageable.class))).thenReturn(Page.empty());
        when(currentUser.getCurrentUser()).thenReturn(new User());
        when(orders.findAllByOrderByCreatedAtDesc(any(Pageable.class))).thenReturn(Page.empty());
        when(orders.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDesc(
                any(), any(), any(Pageable.class))).thenReturn(Page.empty());
        when(orders.findByOrderStatusInOrderByCreatedAtAsc(anyCollection(), any(Pageable.class)))
                .thenReturn(Page.empty());
        when(missions.findByStatusInOrderByScheduledStartAtAsc(anyCollection(), any(Pageable.class)))
                .thenReturn(Page.empty());
        when(missions.findByStatusInOrderByUpdatedAtDesc(anyCollection(), any(Pageable.class)))
                .thenReturn(Page.empty());
        when(missions.findMissingResources(anyCollection(), any(Pageable.class))).thenReturn(List.of());
        when(invoices.findDepositPaymentIssues(any(Pageable.class))).thenReturn(List.of());
        when(orders.findQuoteReadyOrders(anyCollection(), anyCollection(), anyCollection(), any(Pageable.class)))
                .thenReturn(Page.empty());
        when(checklistItems.findByPricingStatusOrderByCreatedAtAsc(any(), any(Pageable.class))).thenReturn(List.of());
        when(checklistItems.findByPricingStatusAndSourceTypeInOrderByCreatedAtAsc(any(), anyCollection(), any(Pageable.class)))
                .thenReturn(List.of());
        when(quotes.findByStatusInOrderByUpdatedAtDesc(anyCollection(), any(Pageable.class))).thenReturn(List.of());
        when(payments.findByStatusOrderByPaidAtDesc(any(), any(Pageable.class))).thenReturn(List.of());
        when(audits.findAllByOrderByReviewedAtDesc(any(Pageable.class))).thenReturn(List.of());
    }

    @Test
    void summaryUsesDatabaseCountsWithUnambiguousUnits() {
        when(orders.countByOrderStatus(OrderStatus.PENDING)).thenReturn(12L);
        when(checklistItems.countByPricingStatusAndSourceTypeIn(
                eq(ChecklistPricingStatus.NEEDS_MANAGER_REVIEW), anyCollection())).thenReturn(5L);
        when(quotes.countCurrentDashboardQuotes(eq(com.ondemandmonitoring.finance.enums.QuoteStatus.APPROVED), any())).thenReturn(7L);
        when(invoices.countWaitingDeposit(anyCollection(), any())).thenReturn(4L);
        when(missions.countByStatusIn(anyCollection())).thenReturn(8L, 2L);
        when(checklistItems.countByPricingStatus(ChecklistPricingStatus.BLOCKED_BY_POLICY)).thenReturn(1L);
        when(invoices.countDepositPaymentIssues()).thenReturn(1L);
        when(missions.countMissingResources(anyCollection())).thenReturn(2L);

        var dashboard = service.getDashboard();

        assertThat(dashboard.summary().pendingOrderCount()).isEqualTo(12);
        assertThat(dashboard.summary().pendingAdditionalChecklistCount()).isEqualTo(5);
        assertThat(dashboard.summary().waitingDepositCount()).isEqualTo(4);
        assertThat(dashboard.summary().activeMissionCount()).isEqualTo(8);
        assertThat(dashboard.summary().attentionRequiredCount()).isEqualTo(6);
        verify(checklistItems).countByPricingStatusAndSourceTypeIn(
                eq(ChecklistPricingStatus.NEEDS_MANAGER_REVIEW),
                org.mockito.ArgumentMatchers.argThat(sourceTypes ->
                        sourceTypes.size() == 2
                                && sourceTypes.contains(OrderChecklistSourceType.CUSTOMER_SELECTED)
                                && sourceTypes.contains(OrderChecklistSourceType.CUSTOMER_CUSTOM)));
        verify(invoices).countWaitingDeposit(eq(List.of(InvoiceStatus.ISSUED, InvoiceStatus.PARTIALLY_PAID)), any());
        verify(invoices).countOrdersWithDepositPaid();
    }

    @Test
    void serviceResolvesAuthenticatedManagerAndLimitsPreviewQueries() {
        service.getDashboard();
        verify(currentUser).getCurrentUser();
        verify(orders).findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDesc(any(), any(),
                org.mockito.ArgumentMatchers.argThat(page -> page.getPageSize() == 5));
    }

    @Test
    void sevenDayRangeUsesDailyAggregationWithoutFilteringCurrentWorkload() {
        when(checklistItems.countByPricingStatusAndSourceTypeIn(
                eq(ChecklistPricingStatus.NEEDS_MANAGER_REVIEW), anyCollection())).thenReturn(9L);

        var dashboard = service.getDashboard("7D", null, null);

        assertThat(dashboard.summary().pendingAdditionalChecklistCount()).isEqualTo(9);
        verify(analytics).missionTrend(any(), any(), eq("day"));
    }

    @Test
    void ninetyDayRangeUsesWeeklyAggregation() {
        service.getDashboard("90D", null, null);
        verify(analytics).missionTrend(any(), any(), eq("week"));
        verify(analytics).finance(any(), any(), eq("day"));
    }
    @Test
    void pendingOrderAndItsAdditionalPricingAppearAsOneReviewTask() {
        var order = new com.ondemandmonitoring.order.domain.Order();
        order.setId("order-1");
        order.setOrderCode("ORD-1");
        order.setOrderStatus(OrderStatus.UNDER_REVIEW);
        var first = new com.ondemandmonitoring.order.domain.OrderChecklistItem();
        first.setId("item-1");
        first.setOrder(order);
        first.setPricingStatus(ChecklistPricingStatus.NEEDS_MANAGER_REVIEW);
        var second = new com.ondemandmonitoring.order.domain.OrderChecklistItem();
        second.setId("item-2");
        second.setOrder(order);
        second.setPricingStatus(ChecklistPricingStatus.NEEDS_MANAGER_REVIEW);
        when(checklistItems.findByPricingStatusAndSourceTypeInOrderByCreatedAtAsc(
                any(), anyCollection(), any(Pageable.class))).thenReturn(List.of(first, second));
        when(orders.findByOrderStatusInOrderByCreatedAtAsc(anyCollection(), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(order)));

        var dashboard = service.getDashboard();

        assertThat(dashboard.actionItems()).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo("ORDER_PENDING");
            assertThat(action.orderId()).isEqualTo("order-1");
            assertThat(action.title()).contains("giá bổ sung");
            assertThat(action.actionType()).isEqualTo("VIEW_ORDER");
        });
    }

    @Test
    void approvedOrderPricingRemainsASeparatePricingAction() {
        var order = new com.ondemandmonitoring.order.domain.Order();
        order.setId("approved-order");
        order.setOrderStatus(OrderStatus.APPROVED);
        var item = new com.ondemandmonitoring.order.domain.OrderChecklistItem();
        item.setId("item");
        item.setOrder(order);
        item.setPricingStatus(ChecklistPricingStatus.NEEDS_MANAGER_REVIEW);
        when(checklistItems.findByPricingStatusAndSourceTypeInOrderByCreatedAtAsc(
                any(), anyCollection(), any(Pageable.class))).thenReturn(List.of(item));

        assertThat(service.getDashboard().actionItems()).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo("ADDITIONAL_CHECKLIST_PRICING");
            assertThat(action.actionType()).isEqualTo("REVIEW_PRICING");
        });
    }
    @Test
    void draftMissionsArePlanningTasksInsteadOfMissingResourceIncidents() {
        service.getDashboard();
        verify(missions).countMissingResources(org.mockito.ArgumentMatchers.argThat(statuses ->
                !statuses.contains(com.ondemandmonitoring.mission.enums.MissionStatus.PLANNING)));
        verify(devices).countCurrentMainMissionsByStatus(
                com.ondemandmonitoring.mission.enums.MissionDeviceAssignmentStatus.IN_PROGRESS);
    }

    @Test
    void activeMissionUsesTheUnreleasedMainDeviceOperationStatus() {
        var order = new com.ondemandmonitoring.order.domain.Order();
        order.setId("order");
        var mission = new com.ondemandmonitoring.mission.domain.Mission();
        mission.setId("mission");
        mission.setOrder(order);
        mission.setStatus(com.ondemandmonitoring.mission.enums.MissionStatus.IN_PROGRESS);
        var drone = new com.ondemandmonitoring.device.domain.Device();
        drone.setDeviceCode("DRN-001");
        var stale = new com.ondemandmonitoring.mission.domain.MissionDeviceAssignment();
        stale.setMission(mission); stale.setDevice(drone);
        stale.setDeviceRole(com.ondemandmonitoring.mission.enums.DeviceRole.MAIN);
        stale.setReleasedAt(java.time.Instant.now());
        stale.setStatus(com.ondemandmonitoring.mission.enums.MissionDeviceAssignmentStatus.IN_PROGRESS);
        var current = new com.ondemandmonitoring.mission.domain.MissionDeviceAssignment();
        current.setMission(mission); current.setDevice(drone);
        current.setDeviceRole(com.ondemandmonitoring.mission.enums.DeviceRole.MAIN);
        current.setStatus(com.ondemandmonitoring.mission.enums.MissionDeviceAssignmentStatus.COMPLETED);
        when(missions.findByStatusInOrderByScheduledStartAtAsc(anyCollection(), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(mission)));
        when(devices.findAllByMissionIdInAndIsCurrentTrue(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(stale, current));
        assertThat(service.getDashboard().activeMissions()).singleElement()
                .satisfies(item -> assertThat(item.operationStatus()).isEqualTo("COMPLETED"));
    }
}
