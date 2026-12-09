package com.ondemandmonitoring.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.enums.MissionStatus;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.finance.repository.PaymentRepository;
import com.ondemandmonitoring.mission.repository.MissionStaffAssignmentRepository;
import com.ondemandmonitoring.notification.dto.NotificationType;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.role.domain.Role;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class NotificationFeedServiceTest {

    @Mock
    private AuthenticatedUserResolver currentUser;
    @Mock
    private OrderRepository orders;
    @Mock
    private MissionRepository missions;
    @Mock
    private PaymentRepository payments;
    @Mock
    private MissionStaffAssignmentRepository staffAssignments;
    @Mock
    private com.ondemandmonitoring.mission.repository.MissionDeviceAssignmentRepository deviceAssignments;
    @Mock
    private ContractNotificationService contractNotifications;
    @Mock
    private FeedbackNotificationService feedbackNotifications;
    @Mock
    private com.ondemandmonitoring.finance.repository.InvoiceRepository invoices;
    @Mock
    private com.ondemandmonitoring.mission.service.impl.ManagerMissionActionService missionActions;
    @Mock
    private com.ondemandmonitoring.delivery.repository.ResultReviewRoundRepository reviewRounds;
    @InjectMocks
    private NotificationFeedService service;

    @Test
    void staffFeedOnlyQueriesMissionsWithCurrentAssignments() {
        when(currentUser.getCurrentUser()).thenReturn(user("staff-1", RoleCode.STAFF));
        Mission mission = mission("mission-1", "MS-1", MissionStatus.READY);
        when(missions.findCurrentAssignmentsForStaff(eq("staff-1"), any(), any(Pageable.class)))
                .thenReturn(List.of(mission));

        var response = service.listForCurrentUser(30);

        assertEquals(1, response.items().size());
        assertEquals(NotificationType.MISSION_ASSIGNED, response.items().get(0).type());
        assertEquals("mission-1", response.items().get(0).entityId());
        verify(missions).findCurrentAssignmentsForStaff(eq("staff-1"), any(), any(Pageable.class));
    }

    @Test
    void managerFeedMapsAwaitingReviewAndFailureToManagerActionTypes() {
        when(currentUser.getCurrentUser()).thenReturn(user("manager-1", RoleCode.MANAGER));
        when(orders.findByInformationSubmittedAtIsNotNullOrderByInformationSubmittedAtDesc(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        Mission review = mission("mission-1", "MS-1", MissionStatus.AWAITING_REVIEW);
        Mission failed = mission("mission-2", "MS-2", MissionStatus.FAILED);
        when(orders.findByOrderStatusInOrderByCreatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.<Order>of()));
        when(missions.findByStatusInOrderByUpdatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(review, failed)));

        var response = service.listForCurrentUser(30);

        assertEquals(2, response.items().size());
        assertEquals(NotificationType.MISSION_REVIEW_REQUIRED, response.items().get(0).type());
        assertEquals(NotificationType.MISSION_WARNING, response.items().get(1).type());
    }

    @Test
    void customerIsToldWhenAPublishedResultAwaitsReview() {
        when(currentUser.getCurrentUser()).thenReturn(user("customer-1", RoleCode.CUSTOMER));
        var round = new com.ondemandmonitoring.delivery.domain.ResultReviewRound();
        round.setId("round-1");
        round.setOrder(order("order-1", "ORD-1", OrderStatus.IN_PROGRESS));
        round.setMissionId("mission-1");
        round.setPublishedAt(Instant.parse("2026-12-08T09:00:00Z"));
        when(reviewRounds.findCustomerRounds(eq("customer-1"),
                eq(com.ondemandmonitoring.delivery.enums.ResultReviewRoundStatus.OPEN), any(Pageable.class)))
                .thenReturn(List.of(round));
        when(orders.findByCustomer_IdOrderByCreatedAtDesc(eq("customer-1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        when(missions.findByOrder_Customer_IdAndStatusIn(eq("customer-1"), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var item = service.listForCurrentUser(30).items().getFirst();

        assertEquals(NotificationType.ORDER_RESULT_AVAILABLE, item.type());
        assertEquals("order-1", item.entityId());
        assertEquals("review-round:round-1:result_available", item.id());
    }

    @Test
    void customerFeedShowsTheLatestOrderApprovalStatus() {
        when(currentUser.getCurrentUser()).thenReturn(user("customer-1", RoleCode.CUSTOMER));
        Order order = new Order();
        order.setId("order-1");
        order.setOrderCode("ORD-1");
        order.setOrderStatus(OrderStatus.APPROVED);
        order.setCreatedAt(Instant.parse("2026-11-12T09:00:00Z"));
        order.setUpdatedAt(Instant.parse("2026-11-12T10:00:00Z"));
        order.setReviewAt(Instant.parse("2026-11-12T09:59:00Z"));
        when(orders.findByCustomer_IdOrderByCreatedAtDesc(eq("customer-1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(order)));
        when(missions.findByOrder_Customer_IdAndStatusIn(eq("customer-1"), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var response = service.listForCurrentUser(30);

        assertEquals(1, response.items().size());
        assertEquals(NotificationType.ORDER_APPROVED, response.items().get(0).type());
        assertEquals("order-1", response.items().get(0).entityId());
        assertEquals(Instant.parse("2026-11-12T09:59:00Z"), response.items().get(0).createdAt());
    }

    @Test
    void eachChecklistCorrectionRequestProducesANewCustomerNotification() {
        when(currentUser.getCurrentUser()).thenReturn(user("customer-1", RoleCode.CUSTOMER));
        Order order = new Order(); order.setId("order-1"); order.setOrderCode("ORD-1");
        order.setCreatedAt(Instant.parse("2026-11-29T01:00:00Z"));
        order.setOrderStatus(OrderStatus.NEEDS_INFO); order.setRequestedUpdateScope("CHECKLIST");
        order.setReviewAt(Instant.parse("2026-11-30T01:00:00Z"));
        when(orders.findByCustomer_IdOrderByCreatedAtDesc(eq("customer-1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(order)));
        when(missions.findByOrder_Customer_IdAndStatusIn(eq("customer-1"), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        var first = service.listForCurrentUser(30).items().getFirst();
        assertEquals(NotificationType.ORDER_NEEDS_INFO, first.type());
        order.setReviewAt(Instant.parse("2026-11-30T02:00:00Z"));
        var second = service.listForCurrentUser(30).items().getFirst();
        org.junit.jupiter.api.Assertions.assertNotEquals(first.id(), second.id());
    }

    @Test
    void managerFeedIncludesOnlyNewOrdersThatNeedReview() {
        when(currentUser.getCurrentUser()).thenReturn(user("manager-1", RoleCode.MANAGER));
        when(orders.findByInformationSubmittedAtIsNotNullOrderByInformationSubmittedAtDesc(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        Order pending = order("order-1", "ORD-1", OrderStatus.PENDING);
        when(orders.findByOrderStatusInOrderByCreatedAtDesc(eq(List.of(OrderStatus.PENDING)), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(pending)));
        when(missions.findByStatusInOrderByUpdatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var response = service.listForCurrentUser(30);

        assertEquals(1, response.items().size());
        assertEquals(NotificationType.ORDER_CREATED, response.items().get(0).type());
        verify(orders).findByOrderStatusInOrderByCreatedAtDesc(
                eq(List.of(OrderStatus.PENDING)), any(Pageable.class));
    }

    @Test
    void customerFeedReceivesTheUnderReviewStatusForTheirOwnOrder() {
        when(currentUser.getCurrentUser()).thenReturn(user("customer-1", RoleCode.CUSTOMER));
        Order underReview = order("order-1", "ORD-1", OrderStatus.UNDER_REVIEW);
        when(orders.findByCustomer_IdOrderByCreatedAtDesc(eq("customer-1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(underReview)));
        when(missions.findByOrder_Customer_IdAndStatusIn(eq("customer-1"), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var response = service.listForCurrentUser(30);

        assertEquals(1, response.items().size());
        assertEquals(NotificationType.ORDER_UNDER_REVIEW, response.items().get(0).type());
        assertEquals("order-1", response.items().get(0).entityId());
    }

    @Test
    void adminDoesNotReceiveManagerOnlyOperationalActions() {
        when(currentUser.getCurrentUser()).thenReturn(user("admin-1", RoleCode.ADMIN));
        assertEquals(0, service.listForCurrentUser(30).items().size());
        org.mockito.Mockito.verifyNoInteractions(orders, missions, missionActions);
    }

    @Test
    void managerActionsCarryTheSameScopeAndIdentityAsTheMissionList() {
        when(currentUser.getCurrentUser()).thenReturn(user("manager-1", RoleCode.MANAGER));
        when(orders.findByOrderStatusInOrderByCreatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        when(orders.findByInformationSubmittedAtIsNotNullOrderByInformationSubmittedAtDesc(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        when(missions.findByStatusInOrderByUpdatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        var action = new com.ondemandmonitoring.mission.dto.response.ManagerMissionActionResponse(
                "revision:case:source", com.ondemandmonitoring.mission.dto.response.ManagerMissionActionResponse.Kind.CUSTOMER_REVISION,
                "source", "order", "MS-1", "source", "case", null, Instant.parse("2026-11-29T00:00:00Z"));
        when(missionActions.list()).thenReturn(List.of(action));
        var notification = service.listForCurrentUser(30).items().getFirst();
        assertEquals(NotificationType.MANAGER_MISSION_ACTION_REQUIRED, notification.type());
        assertEquals(action, notification.action());
        assertEquals(action.id() + ":" + action.occurredAt(), notification.id());
        assertEquals(notification, service.listForCurrentUser(30).items().getFirst());
        when(missionActions.list()).thenReturn(List.of());
        assertEquals(0, service.listForCurrentUser(30).items().size());
    }

    @Test
    void customerResubmissionHasANewIdentityAndRemainsVisibleAfterReviewStarts() {
        when(currentUser.getCurrentUser()).thenReturn(user("manager-1", RoleCode.MANAGER));
        Order pending = order("order-1", "ORD-1", OrderStatus.PENDING);
        Instant firstSubmission = Instant.parse("2026-11-15T01:00:00Z");
        pending.setInformationSubmittedAt(firstSubmission);
        when(orders.findByOrderStatusInOrderByCreatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(pending)));
        when(orders.findByInformationSubmittedAtIsNotNullOrderByInformationSubmittedAtDesc(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(pending)));
        when(missions.findByStatusInOrderByUpdatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var first = service.listForCurrentUser(30).items();
        assertEquals(1, first.size());
        assertEquals(NotificationType.ORDER_INFORMATION_SUBMITTED, first.get(0).type());
        assertEquals(firstSubmission, first.get(0).createdAt());
        assertEquals("order-1", first.get(0).entityId());

        Instant nextSubmission = firstSubmission.plusSeconds(60);
        pending.setInformationSubmittedAt(nextSubmission);
        pending.setOrderStatus(OrderStatus.UNDER_REVIEW);
        when(orders.findByOrderStatusInOrderByCreatedAtDesc(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        var next = service.listForCurrentUser(30).items();
        assertEquals(1, next.size());
        assertEquals(nextSubmission, next.get(0).createdAt());
        org.junit.jupiter.api.Assertions.assertNotEquals(first.get(0).id(), next.get(0).id());
    }

    private static User user(String id, RoleCode code) {
        User user = new User();
        user.setId(id);
        Role role = new Role();
        role.setCode(code);
        user.setRole(role);
        return user;
    }

    private static Mission mission(String id, String code, MissionStatus status) {
        Mission mission = new Mission();
        mission.setId(id);
        mission.setMissionCode(code);
        mission.setStatus(status);
        mission.setCreatedAt(Instant.parse("2026-11-12T10:00:00Z"));
        mission.setUpdatedAt(Instant.parse("2026-11-12T10:00:00Z"));
        Order order = new Order();
        order.setId("order-1");
        mission.setOrder(order);
        return mission;
    }

    private static Order order(String id, String code, OrderStatus status) {
        Order order = new Order();
        order.setId(id);
        order.setOrderCode(code);
        order.setOrderStatus(status);
        order.setCreatedAt(Instant.parse("2026-11-12T10:00:00Z"));
        order.setUpdatedAt(Instant.parse("2026-11-12T10:00:00Z"));
        return order;
    }
}
