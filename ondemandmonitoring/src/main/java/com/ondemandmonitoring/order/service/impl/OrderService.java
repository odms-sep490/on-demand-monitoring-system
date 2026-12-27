package com.ondemandmonitoring.order.service.impl;

import com.ondemandmonitoring.notification.websocket.OrderChange;
import com.ondemandmonitoring.order.objectservice.OrderServiceReader;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.finance.dto.ChecklistGuidanceSnapshot;
import com.ondemandmonitoring.finance.enums.QuoteStatus;
import com.ondemandmonitoring.finance.enums.InvoiceStatus;
import com.ondemandmonitoring.finance.repository.InvoiceRepository;
import com.ondemandmonitoring.finance.repository.QuoteRepository;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import java.util.Map;
import java.util.HashMap;
import java.util.stream.Collectors;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderDeliverable;
import com.ondemandmonitoring.order.dto.request.OrderCreateRequest;
import com.ondemandmonitoring.order.dto.request.OrderDeliverableRequest;
import com.ondemandmonitoring.order.dto.request.FlightAreaReviewRequest;
import com.ondemandmonitoring.order.dto.request.LegalReviewResolutionRequest;
import com.ondemandmonitoring.order.dto.request.PermitCancellationProposalRequest;
import com.ondemandmonitoring.order.dto.OrderAuthorizationDocument;
import com.ondemandmonitoring.order.dto.response.OrderCreateResponse;
import com.ondemandmonitoring.order.enums.OrderPermitStatus;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.enums.DocumentVerificationStatus;
import com.ondemandmonitoring.order.enums.LegalReviewStatus;
import com.ondemandmonitoring.order.mapper.OrderMapper;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.order.service.IOrderService;
import com.ondemandmonitoring.order.service.IOrderChecklistSnapshotService;
import com.ondemandmonitoring.order.util.GeoReader;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.review.service.OrderReviewRecordInitializer;
import com.ondemandmonitoring.service.domain.DeliverableType;
import com.ondemandmonitoring.service.domain.Service;
import com.ondemandmonitoring.service.repository.DeliverableTypeRepository;
import com.ondemandmonitoring.service.repository.ServiceDeliverableRepository;
import com.ondemandmonitoring.service.repository.ServiceRepository;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.repository.CustomerProfileRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.ArrayList;
import java.util.List;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.prepost.PreAuthorize;

@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class OrderService implements IOrderService {

    @lombok.experimental.NonFinal
    private java.util.function.Consumer<OrderChange> orderChanges = ignored -> {};

    @org.springframework.beans.factory.annotation.Autowired
    void registerOrderEvents(org.springframework.context.ApplicationEventPublisher publisher) {
        orderChanges = publisher::publishEvent;
    }



    private static final DateTimeFormatter ORDER_CODE_DATE_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.ondemandmonitoring.order.draft.OrderScopeService scopeHistory;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired
    OrderServiceReader serviceReader;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.ondemandmonitoring.order.workflow.OrderWorkflowService workflow;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    com.ondemandmonitoring.order.draft.ManagerScopeReview managerReview;

    OrderRepository orderRepository;
    ServiceRepository serviceRepository;
    DeliverableTypeRepository deliverableTypeRepository;
    ServiceDeliverableRepository serviceDeliverableRepository;
    AuthenticatedUserResolver authenticatedUserResolver;
    CustomerProfileRepository customerProfileRepository;
    OrderMapper orderMapper;
    IOrderChecklistSnapshotService checklistSnapshots;
    OrderReviewRecordInitializer reviewRecords;
    QuoteRepository quoteRepository;
    InvoiceRepository invoiceRepository;
    com.ondemandmonitoring.order.policy.OrderPolicyService orderPolicies;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired
    FlightScheduleSettingsService flightScheduleSettings;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired
    com.ondemandmonitoring.refund.service.RefundService refunds;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired
    com.ondemandmonitoring.mission.service.IMissionService missionService;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired
    com.ondemandmonitoring.mission.repository.MissionRepository missionRepository;

    @lombok.experimental.NonFinal
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.ondemandmonitoring.finance.service.impl.ObjectChecklistBridge objectChecklistBridge;

    MonitoringAreaService monitoringAreas;

    private String validateServiceArea(Point point, Polygon area) {
        if (point == null || !area.covers(point)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Điểm giám sát phải nằm trong vùng đã vẽ.");
        }
        return monitoringAreas.validateForOrder(area);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderCreateResponse startReview(String orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        if (reviewRecords != null) {
            reviewRecords.initialize(order);
        }
        if (order.getOrderStatus() == OrderStatus.UNDER_REVIEW) {
            return toResponse(order);
        }
        if (order.getOrderStatus() != OrderStatus.PENDING) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only PENDING orders can enter review");
        }
        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.ORDER_STATUS_CHANGED));
        order.setOrderStatus(OrderStatus.UNDER_REVIEW);
        OrderCreateResponse saved = toResponse(orderRepository.save(order));
        if (workflow != null) {
            workflow.syncReviewStarted(orderId, currentActorId());
        }
        return saved;
    }

    private String currentActorId() {
        String id = authenticatedUserResolver.getCurrentUserId();
        if (id != null) return id;
        User current = authenticatedUserResolver.getCurrentUser();
        return current != null ? current.getId() : null;
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyAuthority('ROLE_CUSTOMER','ROLE_MANAGER','ROLE_ADMIN')")
    public OrderCreateResponse cancelBeforeReview(String orderId) {
        return cancelBeforeReview(orderId, null);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyAuthority('ROLE_CUSTOMER','ROLE_MANAGER','ROLE_ADMIN')")
    public OrderCreateResponse cancelBeforeReview(String orderId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        var authentication = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        boolean manager = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_MANAGER".equals(authority.getAuthority())
                        || "ROLE_ADMIN".equals(authority.getAuthority()));
        String cancellationNote = trimToNull(reason);
        if (manager && cancellationNote == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "A cancellation reason is required");
        }
        if (cancellationNote != null && cancellationNote.length() > 1000) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Cancellation reason cannot exceed 1000 characters");
        }
        User customer = manager ? null : authenticatedUserResolver.getCurrentUser();
        if (!manager && (order.getCustomer() == null || !order.getCustomer().getId().equals(customer.getId()))) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This order does not belong to the current customer");
        }
        boolean managerCanCancel = manager
                && order.getOrderStatus() != OrderStatus.CANCELLED
                && order.getOrderStatus() != OrderStatus.COMPLETED
                && order.getOrderStatus() != OrderStatus.REJECTED;
        boolean checklistCorrection = order.getOrderStatus() == OrderStatus.NEEDS_INFO
                && "CHECKLIST".equals(order.getRequestedUpdateScope());
        if (order.getOrderStatus() != OrderStatus.PENDING && !checklistCorrection && !managerCanCancel) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Order cannot be cancelled in its current state");
        }
        if (manager) {
            missionService.cancelUnstartedMissionsForOrder(orderId, cancellationNote);
        }
        order.setOrderStatus(OrderStatus.CANCELLED);
        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.ORDER_STATUS_CHANGED));
        order.setCancellationReason(manager
                ? com.ondemandmonitoring.order.enums.OrderCancellationReason.MANAGER_REQUEST
                : com.ondemandmonitoring.order.enums.OrderCancellationReason.CUSTOMER_REQUEST);
        order.setCancellationNote(cancellationNote);
        order.setCancelledAt(Instant.now());
        if (manager) {
            refunds.requestDepositRefundOnOrderCancellation(orderId, cancellationNote);
        }
        OrderCreateResponse saved = toResponse(orderRepository.save(order));
        if (workflow != null) {
            String actorId = customer != null ? customer.getId() : currentActorId();
            workflow.syncFinished(orderId, actorId, cancellationNote != null ? cancellationNote : "Order cancelled");
        }
        return saved;
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderCreateResponse approveOrder(String orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));

        if (order.getOrderStatus() == OrderStatus.APPROVED) {
            return toResponse(order);
        }

        if (order.getOrderStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only UNDER_REVIEW orders can be approved");
        }
        if (order.ensureFlightAreaReview().getLegalReviewStatus() != LegalReviewStatus.NOT_REQUIRED
                && order.ensureFlightAreaReview().getLegalReviewStatus() != LegalReviewStatus.APPROVED
                && order.ensureFlightAreaReview().getLegalReviewStatus() != LegalReviewStatus.PENDING_PERMIT) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Order legal review is not ready for approval");
        }

        order.setOrderStatus(OrderStatus.APPROVED);
        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.ORDER_STATUS_CHANGED));
        order.setReviewBy(authenticatedUserResolver.getCurrentUser());
        order.setReviewAt(Instant.now());
        orderRepository.save(order);

        return toResponse(order);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderCreateResponse reviewFlightArea(String orderId, FlightAreaReviewRequest request) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        if (order.getOrderStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only UNDER_REVIEW orders can be reviewed");
        }
        String reason = trimToNull(request.reason());
        String note = trimToNull(request.note());
        if (request.status() != LegalReviewStatus.NOT_REQUIRED
                && request.status() != LegalReviewStatus.PENDING_PERMIT
                && request.status() != LegalReviewStatus.REJECTED) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Initial legal review must be NOT_REQUIRED, PENDING_PERMIT, or REJECTED");
        }
        if (request.status() == LegalReviewStatus.REJECTED && reason == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "A reason is required for an unsuitable area");
        }
        var areaReview = order.ensureFlightAreaReview();
        areaReview.setLegalReviewStatus(request.status());
        areaReview.setFlightAreaReviewReason(reason);
        areaReview.setFlightAreaReviewNote(note);
        if (request.requestedScopeFeasible() != null) {
            areaReview.setRequestedScopeFeasible(request.requestedScopeFeasible());
        }
        areaReview.setFlightAreaReviewedBy(authenticatedUserResolver.getCurrentUser());
        areaReview.setFlightAreaReviewedAt(Instant.now());
        return toResponse(orderRepository.save(order));
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderCreateResponse resolveLegalReview(String orderId, LegalReviewResolutionRequest request) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        // The permit may still be pending after the order was approved and invoiced.
        var areaReview = order.ensureFlightAreaReview();
        if ((order.getOrderStatus() != OrderStatus.PENDING
                && order.getOrderStatus() != OrderStatus.UNDER_REVIEW
                && order.getOrderStatus() != OrderStatus.APPROVED)
                || areaReview.getLegalReviewStatus() != LegalReviewStatus.PENDING_PERMIT) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Only an order pending external permit verification can be resolved");
        }
        if (request.status() != LegalReviewStatus.APPROVED
                && request.status() != LegalReviewStatus.REJECTED) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Resolution must be APPROVED or REJECTED");
        }
        areaReview.setLegalReviewStatus(request.status());
        areaReview.setFlightAreaReviewNote(trimToNull(request.note()));
        areaReview.setFlightAreaReviewedBy(authenticatedUserResolver.getCurrentUser());
        areaReview.setFlightAreaReviewedAt(Instant.now());
        if (request.status() == LegalReviewStatus.REJECTED) {
            areaReview.setFlightAreaReviewReason("Permit verification was rejected");
        }
        return toResponse(orderRepository.save(order));
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderCreateResponse cancelAfterPermitRejection(
            String orderId, PermitCancellationProposalRequest request) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        if (order.getOrderStatus() == OrderStatus.COMPLETED
                || order.getOrderStatus() == OrderStatus.CANCELLED
                || order.getOrderStatus() == OrderStatus.REJECTED) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "A cancellation proposal cannot be created for a terminal order");
        }
        var areaReview = order.ensureFlightAreaReview();
        if (areaReview.getLegalReviewStatus() != LegalReviewStatus.REJECTED) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "A permit cancellation proposal requires a rejected permit");
        }
        areaReview.setFlightAreaReviewReason("PERMIT_REJECTED_ORDER_CANCELLED");
        areaReview.setFlightAreaReviewNote(request.reason().trim());
        areaReview.setFlightAreaReviewedBy(authenticatedUserResolver.getCurrentUser());
        areaReview.setFlightAreaReviewedAt(Instant.now());
        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.ORDER_STATUS_CHANGED));
        order.setOrderStatus(OrderStatus.CANCELLED);
        order.setCancellationReason(com.ondemandmonitoring.order.enums.OrderCancellationReason.PERMIT_REJECTED);
        order.setCancelledAt(Instant.now());
        OrderCreateResponse saved = toResponse(orderRepository.save(order));
        if (workflow != null) {
            workflow.syncFinished(orderId, currentActorId(), request.reason());
        }
        return saved;
    }

    @Override
    @Transactional
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderCreateResponse createOrder(OrderCreateRequest request) {

        Order order = prepareOrder(request);
        Order savedOrder = orderRepository.save(order);
        var items = checklistSnapshots.capture(savedOrder, request.getChecklistItems());
        reviewRecords.initialize(savedOrder);
        orderRepository.flush();
        orderChanges.accept(new OrderChange(savedOrder.getId(), OrderChange.Kind.ORDER_SUBMITTED));
        OrderCreateResponse response = orderMapper.toResponse(savedOrder);
        OrderServiceReader.single(response);
        enrichCustomerProfile(response, savedOrder);
        response.setChecklistItems(items);
        checklistSnapshots.enrichOrderResponse(savedOrder, response, false);
        return response;
    }

    /** Same preparation as submission, with no order/snapshot writes. */
    private Order prepareOrder(OrderCreateRequest request) {
        // 1. Resolve Customer from logged-in user session
        User customer = authenticatedUserResolver.getCurrentUser();

        // 2. Validate & fetch Service
        Service service = serviceRepository.findByIdForUpdate(request.getServiceId())
                .orElseThrow(() -> new ApiException(ErrorCode.SERVICE_NOT_FOUND,
                        "Service not found with id: " + request.getServiceId()));
        if (!Boolean.TRUE.equals(service.getIsActive())) {
            throw new ApiException(ErrorCode.SERVICE_INACTIVE);
        }

        // 3. Validate the requested time window
        validateTimeWindow(request.getStartTime(), request.getEndTime());

        // 4. Validate Date Range
        int noticeDays = flightScheduleSettings == null ? 7 : flightScheduleSettings.minimumNoticeDays();
        LocalDate earliestFlightDate = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(noticeDays);
        if (request.getPreferredDateFrom().isBefore(earliestFlightDate)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "preferredDateFrom must be at least " + noticeDays + " days after the request date");
        }
        if (request.getPreferredDateFrom().isAfter(request.getPreferredDateTo())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "preferredDateFrom must be before or equal to preferredDateTo");
        }

        // 4c. Delivery options and terms
        if (!Boolean.TRUE.equals(request.getTermsAccepted())) {
            throw new OrderFieldValidationException("termsAccepted",
                    "Terms and data-security commitment must be accepted");
        }
        var acceptance = orderPolicies.accept(request.getPolicyConsent(), customer.getId());
        if (!Boolean.TRUE.equals(request.getMonitoringAuthorizationConfirmed())) {
            throw new OrderFieldValidationException("monitoringAuthorizationConfirmed",
                    "Monitoring authorization must be confirmed");
        }
        List<OrderAuthorizationDocument> authorizationDocuments =
                validateAuthorizationDocuments(request.getMonitoringAuthorizationDocuments());
        int retentionDays = request.getDataRetentionDays() == null ? 30 : request.getDataRetentionDays();
        if (!ALLOWED_RETENTION_DAYS.contains(retentionDays)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "dataRetentionDays must be one of " + ALLOWED_RETENTION_DAYS);
        }

        // 5. Convert & validate GeoJSON geometries
        if (!Double.isFinite(request.getLatitude()) || !Double.isFinite(request.getLongitude())
                || Math.abs(request.getLatitude()) > 90 || Math.abs(request.getLongitude()) > 180) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Location must be valid WGS84 GPS coordinates");
        }
        Point location = GeoReader.createPoint(request.getLongitude(), request.getLatitude());
        if (location == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Invalid location coordinates");
        }
        Polygon targetArea = MonitoringAreaService.parse(request.getCoverageArea());
        String areaWarning = validateServiceArea(location, targetArea);
        location = MonitoringAreaService.representativePoint(targetArea);

        // 5b. The customer self-checks the official portal and declares the result.
        OrderPermitStatus permitStatus = request.getPermitStatus() == null
                ? OrderPermitStatus.NONE : request.getPermitStatus();
        if (permitStatus == OrderPermitStatus.HAVE_PERMIT
                && (request.getPermitNumber() == null || request.getPermitNumber().isBlank())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "permitNumber is required when permitStatus is HAVE_PERMIT");
        }
        if (permitStatus == OrderPermitStatus.HAVE_PERMIT) {
            validatePermitEvidence(request);
        }

        // 6. Validate Deliverables requirement
        if (request.getDeliverables() == null || request.getDeliverables().isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "At least one deliverable is required for this service");
        }

        List<OrderDeliverable> orderDeliverables = new ArrayList<>();
        for (OrderDeliverableRequest delReq : request.getDeliverables()) {
            DeliverableType delType = deliverableTypeRepository.findById(delReq.getDeliverableTypeId())
                    .orElseThrow(() -> new ApiException(ErrorCode.DELIVERABLE_TYPE_NOT_FOUND,
                            "Deliverable type not found with id: " + delReq.getDeliverableTypeId()));

            boolean isAssociated = serviceDeliverableRepository.existsByServiceIdAndDeliverableTypeId(
                    service.getId(), delType.getId());
            if (!isAssociated) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        String.format("Deliverable type '%s' is not associated with service '%s'",
                                delType.getName(), service.getName()));
            }

            OrderDeliverable orderDeliverable = OrderDeliverable.builder()
                    .deliverableType(delType)
                    .requirement(delReq.getRequirement())
                    .build();

            orderDeliverables.add(orderDeliverable);
        }

        // 7. Map and persist order
        Order order = orderMapper.toEntity(request);
        order.setCustomer(customer);
        order.setService(service);
        order.getFlightAreaReview().setMonitoringAreaWarning(areaWarning);
        order.setPoint(location);
        order.setTargetArea(targetArea);
        order.setOrderStatus(OrderStatus.PENDING);
        order.getFlightCompliance().setPermitStatus(permitStatus);
        order.getFlightCompliance().setPermitRequired(permitStatus != OrderPermitStatus.NONE);
        order.getFlightCompliance().setPermitZoneName(null);
        order.getFlightCompliance().setMonitoringAuthorizationConfirmed(true);
        order.getFlightCompliance().setMonitoringRelationship(request.getMonitoringRelationship());
        order.getFlightCompliance().setMonitoringAuthorizationDocuments(authorizationDocuments);
        if (permitStatus == OrderPermitStatus.HAVE_PERMIT) {
            order.getFlightCompliance().setPermitNumber(request.getPermitNumber().strip());
            order.getFlightCompliance().setPermitExpiresOn(request.getPermitExpiresOn());
            order.getFlightCompliance().setPermitDocuments(List.copyOf(request.getPermitDocuments()));
        }
        if (permitStatus != OrderPermitStatus.HAVE_PERMIT) {
            order.getFlightCompliance().setPermitNumber(null);
        }
        if (permitStatus != OrderPermitStatus.HAVE_PERMIT) {
            order.getFlightCompliance().setPermitExpiresOn(null);
            order.getFlightCompliance().setPermitDocuments(null);
        }
        if (order.getFlightPurpose() == null) {
            order.setFlightPurpose(com.ondemandmonitoring.order.enums.OrderFlightPurpose.DEFAULT.name());
        }
        order.setFlightPurpose(validateFlightPurpose(order.getFlightPurpose()));
        order.setDataRetentionDays(retentionDays);
        order.setPolicyAcceptance(acceptance);
        order.setTermsAcceptedAt(acceptance.getAcceptedAt());
        order.setOrderCode(generateUniqueOrderCode());
        order.setReviewBy(null);
        order.setReviewAt(null);

        for (OrderDeliverable od : orderDeliverables) {
            od.setOrder(order);
        }
        order.setDeliverables(orderDeliverables);

        return order;
    }

    private static final class OrderFieldValidationException extends ApiException {
        private final String field;
        private OrderFieldValidationException(String field,String message) {
            super(ErrorCode.INVALID_REQUEST,message);this.field=field;
        }
    }

    @Override
    @Transactional
    @PreAuthorize("hasRole('CUSTOMER')")
    public com.ondemandmonitoring.order.dto.response.OrderDraftValidationResponse validateDraftForReview(OrderCreateRequest request) {
        var errors = new java.util.LinkedHashMap<String,String>();
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            factory.getValidator().validate(request).forEach(v -> errors.put(v.getPropertyPath().toString(), v.getMessage()));
        }
        // Review readiness includes the existing customer's six-step form gates.
        // Submission's legacy defaults remain available to existing API clients.
        if(request.getFlightPurpose()==null || request.getFlightPurpose().isBlank()) errors.put("flightPurpose","Vui lòng chọn mục đích chuyến bay.");
        if(request.getSiteContactName()==null || request.getSiteContactName().isBlank()) errors.put("siteContactName","Vui lòng nhập người liên hệ tại hiện trường.");
        if(request.getSiteContactPhone()==null || request.getSiteContactPhone().isBlank()) errors.put("siteContactPhone","Vui lòng nhập số điện thoại liên hệ.");
        if(request.getAccessNotes()==null || request.getAccessNotes().isBlank()) errors.put("accessNotes","Vui lòng bổ sung điều kiện ra vào.");
        if(request.getChecklistItems()==null || request.getChecklistItems().isEmpty()) errors.put("checklistItems","Vui lòng xác nhận nội dung giám sát.");
        if (errors.isEmpty()) {
            String validationField="business";
            try {
                Order transientOrder = prepareOrder(request);
                validationField="checklistItems";
                checklistSnapshots.validateSelection(transientOrder, request.getChecklistItems());
            } catch (ApiException exception) {
                String message=exception.getMessage();
                String code=exception.getErrorCode().name();
                String field=exception instanceof OrderFieldValidationException fieldError?fieldError.field:
                    code.equals("ORDER_POLICY_CHANGED")?"termsAccepted":code.startsWith("ORDER_CHECKLIST")?"checklistItems":code.startsWith("SERVICE_")?"serviceId":code.startsWith("DELIVERABLE")?"deliverables":validationField;
                for(String candidate:List.of("preferredDateFrom","preferredDateTo","permitNumber","permitExpiresOn","permitDocuments"))
                    if(message!=null && message.contains(candidate)){field=candidate;break;}
                errors.put(field, message);
            }
        }
        return new com.ondemandmonitoring.order.dto.response.OrderDraftValidationResponse(errors.isEmpty(),
                errors.isEmpty() ? request : null, errors);
    }

    private static void appendCustomerFiles(Order order, String key, List<Map<String, Object>> files) {
        var deliverable = order.getDeliverables().stream().findFirst().orElseThrow(
                () -> new ApiException(ErrorCode.INVALID_REQUEST, "Order has no deliverable for attachments"));
        var requirement = new java.util.LinkedHashMap<String, Object>();
        if (deliverable.getRequirement() != null) requirement.putAll(deliverable.getRequirement());
        var attachments = new java.util.ArrayList<Object>();
        if (requirement.get(key) instanceof List<?> existing) attachments.addAll(existing);
        for (var attachment : files) {
            if (!(attachment.get("fileName") instanceof String name) || name.isBlank() || name.length() > 255
                    || !(attachment.get("contentType") instanceof String type) || !(type.startsWith("image/") || ("areaFiles".equals(key)
                    && name.matches("(?i).+\\.(kml|geojson|json|pdf|dxf)")))
                    || !(attachment.get("dataUrl") instanceof String data)
                    || !(data.startsWith("data:" + type + ";base64,")
                        || ("areaFiles".equals(key) && data.startsWith("data:application/octet-stream;base64,"))) || data.length() > 7_000_000) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Invalid attachment");
            }
            attachments.add(attachment);
        }
        requirement.put(key, attachments);
        deliverable.setRequirement(requirement);
    }

    private static List<OrderAuthorizationDocument> validateAuthorizationDocuments(
            List<OrderAuthorizationDocument> documents) {
        if (documents == null || documents.isEmpty()) return List.of();
        if (documents.size() > 10) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "At most 10 authorization documents are allowed");
        }
        return documents.stream().map(document -> {
            if (document == null || document.documentType() == null
                    || document.documentName() == null || document.documentName().isBlank()
                    || document.documentName().length() > 160
                    || (document.otherDocumentType() != null && document.otherDocumentType().length() > 120)
                    || document.fileName() == null || document.fileName().isBlank()
                    || document.contentType() == null
                    || !(document.contentType().equals("application/pdf")
                        || document.contentType().equals("image/jpeg")
                        || document.contentType().equals("image/png"))
                    || document.sizeBytes() <= 0 || document.sizeBytes() > 5 * 1024 * 1024
                    || document.dataUrl() == null || document.dataUrl().isBlank()) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "Invalid monitoring authorization document");
            }
            return new OrderAuthorizationDocument(
                    document.id(), document.documentType(), document.documentName().trim(),
                    document.fileName(), document.contentType(), document.sizeBytes(),
                    document.dataUrl(),
                    document.notes() == null || document.notes().isBlank()
                            ? null : document.notes().trim(),
                    DocumentVerificationStatus.PENDING, null, null, null,
                    document.documentType() == com.ondemandmonitoring.order.enums.CustomerAuthorizationDocumentType.OTHER
                            && document.otherDocumentType() != null && !document.otherDocumentType().isBlank()
                            ? document.otherDocumentType().strip() : null);
        }).toList();
    }

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("@orderAuthorizationService.canViewOrder(#orderId)")
    public OrderCreateResponse getOrderById(String orderId) {
        var order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        var response = toResponse(order);
        if (workflow != null && OrderServiceReader.multiple(order)) {
            workflow.describe(orderId).ifPresent(response::setWorkflow);
        }
        return response;
    }


    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public void rejectOrder(String orderId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));

        if (order.getOrderStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only UNDER_REVIEW orders can be rejected");
        }

        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.ORDER_STATUS_CHANGED));
        order.setOrderStatus(OrderStatus.REJECTED);
        order.setRejectReason(reason);
        order.setReviewAt(java.time.Instant.now());
        orderRepository.save(order);
        if (workflow != null) {
            workflow.syncFinished(orderId, currentActorId(), reason);
        }
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public void requestMoreInformation(String orderId, String reason, String requestedUpdateScope) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));

        if (order.getOrderStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only UNDER_REVIEW orders can request more information");
        }

        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.INFORMATION_REQUESTED));
        order.setOrderStatus(OrderStatus.NEEDS_INFO);
        order.setRejectReason(reason);
        order.setRequestedUpdateScope(
                "LOCATION".equalsIgnoreCase(requestedUpdateScope) ? "LOCATION" : "ADDITIONAL_INFORMATION");
        order.setReviewAt(java.time.Instant.now());
        orderRepository.save(order);
        if (workflow != null) {
            workflow.syncInformationRequested(orderId, currentActorId());
        }
    }

    @Override
    @Transactional
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderCreateResponse submitAdditionalInformation(String orderId,
            com.ondemandmonitoring.order.dto.request.OrderAdditionalInformationRequest request) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        User customer = authenticatedUserResolver.getCurrentUser();
        if (order.getCustomer() == null || !order.getCustomer().getId().equals(customer.getId())) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This order does not belong to the current customer");
        }
        if (order.getOrderStatus() != OrderStatus.NEEDS_INFO) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Order is not waiting for additional information");
        }
        if ("LOCATION".equals(order.getRequestedUpdateScope()) || "CHECKLIST".equals(order.getRequestedUpdateScope())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Update the requested location or checklist instead of submitting unrelated information");
        }
        if (request.siteContactName() != null) order.setSiteContactName(request.siteContactName());
        if (request.siteContactPhone() != null) order.setSiteContactPhone(request.siteContactPhone());
        if (request.accessNotes() != null) order.setAccessNotes(request.accessNotes());
        var compliance = order.ensureFlightCompliance();
        if (request.monitoringRelationship() != null) {
            compliance.setMonitoringRelationship(request.monitoringRelationship());
        }
        if (request.monitoringAuthorizationConfirmed() != null) {
            compliance.setMonitoringAuthorizationConfirmed(request.monitoringAuthorizationConfirmed());
        }
        if (request.monitoringAuthorizationDocuments() != null
                && !request.monitoringAuthorizationDocuments().isEmpty()) {
            List<OrderAuthorizationDocument> uploaded =
                    validateAuthorizationDocuments(request.monitoringAuthorizationDocuments());
            List<OrderAuthorizationDocument> combined = new ArrayList<>(
                    compliance.getMonitoringAuthorizationDocuments() == null
                            ? List.of() : compliance.getMonitoringAuthorizationDocuments());
            combined.addAll(uploaded);
            if (combined.size() > 10) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "At most 10 authorization documents are allowed");
            }
            compliance.setMonitoringAuthorizationDocuments(combined);
        }
        order.setDescription((order.getDescription() == null ? "" : order.getDescription().strip())
                + "\n\nThông tin khách bổ sung: " + request.information().strip());
        order.setOrderStatus(OrderStatus.UNDER_REVIEW);
        order.setRejectReason(null);
        order.setRequestedUpdateScope(null);
        order.setReviewAt(null);
        order.setInformationSubmittedAt(Instant.now());
        orderChanges.accept(new OrderChange(orderId, OrderChange.Kind.INFORMATION_SUBMITTED));
        reviewRecords.reopenFailed(order, request.information());
        if (scopeHistory != null) scopeHistory.updated(orderId, null, true, false, null);
        OrderCreateResponse saved = toResponse(orderRepository.save(order));
        if (workflow != null) {
            workflow.syncInformationSubmitted(orderId);
        }
        return saved;
    }

    @Override
    @Transactional
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderCreateResponse updateCustomerOrder(String orderId,
            com.ondemandmonitoring.order.dto.request.OrderCustomerUpdateRequest request) {
        Order order = orderRepository.findByIdForUpdate(orderId).or(() -> orderRepository.findById(orderId))
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        User customer = authenticatedUserResolver.getCurrentUser();
        if (order.getCustomer() == null || !order.getCustomer().getId().equals(customer.getId()))
            throw new ApiException(ErrorCode.ACCESS_DENIED, "This order does not belong to the current customer");
        if (order.getOrderStatus() == OrderStatus.UNDER_REVIEW) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Order is under review and cannot be edited by the customer");
        }
        if (order.getOrderStatus() != OrderStatus.PENDING && order.getOrderStatus() != OrderStatus.NEEDS_INFO
                && order.getOrderStatus() != OrderStatus.APPROVED)
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only unpaid Orders can be edited");
        var acceptedQuote = quoteRepository.findFirstByOrderIdAndStatusInOrderByQuoteVersionDesc(orderId,
                List.of(QuoteStatus.ACCEPTED_BY_CUSTOMER));
        if (acceptedQuote.isPresent())
            throw new ApiException(ErrorCode.INVALID_REQUEST, "An Order cannot be edited after its quote is accepted");

        if (order.getOrderStatus() == OrderStatus.NEEDS_INFO && "CHECKLIST".equals(order.getRequestedUpdateScope())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Update the requested checklist before submitting the order again");
        }

        boolean pricingInputsChanged = request.coverageArea() != null
                || request.altitudeM() != null
                || request.permitStatus() != null;

        boolean submittingRequestedInformation = order.getOrderStatus() == OrderStatus.NEEDS_INFO;
        boolean submittingLocationCorrection = order.getOrderStatus() == OrderStatus.NEEDS_INFO
                && "LOCATION".equals(order.getRequestedUpdateScope());
        if (submittingLocationCorrection) {
            boolean hasLocation = request.address() != null || request.longitude() != null
                    || request.latitude() != null || request.radiusM() != null
                    || request.coverageArea() != null;
            boolean hasUnrequestedChanges = request.description() != null
                    || request.flightPurpose() != null
                    || request.altitudeM() != null
                    || request.siteContactName() != null || request.siteContactPhone() != null
                    || request.accessNotes() != null || request.monitoringRelationship() != null
                    || request.monitoringAuthorizationConfirmed() != null || request.permitStatus() != null
                    || request.permitNumber() != null || request.permitExpiresOn() != null
                    || request.preferredDateFrom() != null || request.preferredDateTo() != null
                    || request.startTime() != null || request.endTime() != null
                    || request.dataRetentionDays() != null
                    || request.customerAttachments() != null
                    || request.areaFiles() != null
                    || request.removedAreaFileNames() != null
                    || request.removedAuthorizationDocumentIds() != null
                    || (request.monitoringAuthorizationDocuments() != null
                        && !request.monitoringAuthorizationDocuments().isEmpty());
            if (!hasLocation || hasUnrequestedChanges) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "Only the requested monitoring location can be updated");
            }
        }


        if (request.description() != null) {
            if (!java.util.Objects.equals(order.getDescription(), request.description().strip())) {
                order.setCustomerFlightPurposeDraft(null);
                order.setPurposeCustomerConfirmedAt(null);
            }
            order.setDescription(request.description().strip());
        }
        if (request.customerAttachments() != null && !request.customerAttachments().isEmpty()) {
            appendCustomerFiles(order, "customerAttachments", request.customerAttachments());
        }
        if (request.removedAreaFileNames() != null && !request.removedAreaFileNames().isEmpty()) {
            for (var deliverable : order.getDeliverables()) {
                var requirement = deliverable.getRequirement();
                if (requirement == null || !(requirement.get("areaFiles") instanceof List<?> existing)) continue;
                var remaining = existing.stream().filter(file -> !(file instanceof Map<?, ?> entry
                        && entry.get("fileName") instanceof String name
                        && request.removedAreaFileNames().contains(name))).toList();
                if (remaining.size() != existing.size()) {
                    var updated = new java.util.LinkedHashMap<>(requirement);
                    updated.put("areaFiles", remaining);
                    deliverable.setRequirement(updated);
                }
            }
        }
        if (request.areaFiles() != null && !request.areaFiles().isEmpty()) {
            appendCustomerFiles(order, "areaFiles", request.areaFiles());
        }
        if (request.address() != null) order.setAddress(request.address().strip());
        boolean monitoringAreaChanged = false;
        var areaReview = order.ensureFlightAreaReview();
        var compliance = order.ensureFlightCompliance();
        if (request.longitude() != null || request.latitude() != null || request.coverageArea() != null) {
            if (request.longitude() == null || request.latitude() == null || request.coverageArea() == null) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "longitude, latitude and coverageArea must be updated together");
            }
            var point = orderMapper.toPoint(request.longitude(), request.latitude());
            var targetArea = MonitoringAreaService.parse(request.coverageArea());
            monitoringAreaChanged = !java.util.Objects.equals(point, order.getPoint())
                    || !java.util.Objects.equals(targetArea, order.getTargetArea());
            if (monitoringAreaChanged || submittingLocationCorrection) {
                areaReview.setMonitoringAreaWarning(validateServiceArea(point, targetArea));
                order.setPoint(MonitoringAreaService.representativePoint(targetArea));
                order.setTargetArea(targetArea);
            }
        }
        if (request.radiusM() != null) {
            order.getDeliverables().forEach(deliverable -> {
                var requirement = new java.util.LinkedHashMap<String, Object>();
                if (deliverable.getRequirement() != null) requirement.putAll(deliverable.getRequirement());
                requirement.put("radiusM", request.radiusM());
                deliverable.setRequirement(requirement);
            });
        }
        if (request.flightPurpose() != null) order.setFlightPurpose(validateFlightPurpose(request.flightPurpose()));
        if (request.altitudeM() != null) order.setAltitudeM(request.altitudeM());
        if (request.siteContactName() != null) order.setSiteContactName(request.siteContactName().strip());
        if (request.siteContactPhone() != null) order.setSiteContactPhone(request.siteContactPhone().strip());
        if (request.accessNotes() != null) order.setAccessNotes(request.accessNotes().strip());
        if (request.monitoringRelationship() != null) compliance.setMonitoringRelationship(request.monitoringRelationship());
        if (request.monitoringAuthorizationConfirmed() != null) compliance.setMonitoringAuthorizationConfirmed(request.monitoringAuthorizationConfirmed());
        if (request.removedAuthorizationDocumentIds() != null || request.monitoringAuthorizationDocuments() != null) {
            List<OrderAuthorizationDocument> combined = new ArrayList<>(
                    compliance.getMonitoringAuthorizationDocuments() == null
                            ? List.of() : compliance.getMonitoringAuthorizationDocuments());
            if (request.removedAuthorizationDocumentIds() != null) {
                combined.removeIf(document -> request.removedAuthorizationDocumentIds().contains(document.id()));
            }
            if (request.monitoringAuthorizationDocuments() != null) {
                combined.addAll(validateAuthorizationDocuments(request.monitoringAuthorizationDocuments()));
            }
            if (combined.size() > 10) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "At most 10 authorization documents are allowed");
            }
            compliance.setMonitoringAuthorizationDocuments(combined);
        }
        if (request.permitStatus() != null) compliance.setPermitStatus(request.permitStatus());
        if (request.permitNumber() != null) compliance.setPermitNumber(request.permitNumber().strip());
        if (request.permitExpiresOn() != null) compliance.setPermitExpiresOn(request.permitExpiresOn());
        if (request.preferredDateFrom() != null) order.setPreferredDateFrom(request.preferredDateFrom());
        if (request.startTime() != null || request.endTime() != null) {
            validateTimeWindow(request.startTime(), request.endTime());
            order.setStartTime(request.startTime());
            order.setEndTime(request.endTime());
        }
        if (request.preferredDateTo() != null) order.setPreferredDateTo(request.preferredDateTo());
        if (order.getPreferredDateFrom() != null && order.getPreferredDateTo() != null
                && order.getPreferredDateTo().isBefore(order.getPreferredDateFrom()))
            throw new ApiException(ErrorCode.INVALID_REQUEST, "End date cannot be before start date");
        if (request.dataRetentionDays() != null) {
            if (!ALLOWED_RETENTION_DAYS.contains(request.dataRetentionDays()))
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Data retention must be 30 days");
            order.setDataRetentionDays(request.dataRetentionDays());
        }
        if (order.getOrderStatus() == OrderStatus.APPROVED || pricingInputsChanged) {
            quoteRepository.findFirstByOrderIdAndStatusInOrderByQuoteVersionDesc(orderId,
                    List.of(QuoteStatus.DRAFT,
                            QuoteStatus.PENDING_REVIEW,
                            QuoteStatus.APPROVED))
                    .ifPresent(quote -> {
                        quote.setStatus(QuoteStatus.SUPERSEDED);
                        quoteRepository.save(quote);
                    });
            order.setOrderStatus(OrderStatus.PENDING);
            order.setReviewBy(null);
            order.setReviewAt(null);
        }
        if (submittingRequestedInformation) {
            order.setInformationSubmittedAt(Instant.now());
            order.setOrderStatus(OrderStatus.UNDER_REVIEW);
            order.setRejectReason(null);
            order.setRequestedUpdateScope(null);
            order.setReviewAt(null);
        }
        if (submittingLocationCorrection || monitoringAreaChanged) {
            // The previous legal review belongs to the old coordinates and must
            // never be shown as the verdict for the newly submitted area,
            // whatever state the order was edited from.
            areaReview.setLegalReviewStatus(LegalReviewStatus.NOT_REVIEWED);
            areaReview.setRequestedScopeFeasible(null);
            areaReview.setFlightAreaReviewReason(null);
            areaReview.setFlightAreaReviewNote(null);
            areaReview.setFlightAreaReviewedBy(null);
            areaReview.setFlightAreaReviewedAt(null);
            compliance.setPermitRequired(null);
            compliance.setPermitZoneName(null);
            reviewRecords.reopenFailed(order, "Khách hàng đã cập nhật lại khu vực giám sát");
        }
        if (scopeHistory != null) {
            scopeHistory.updated(orderId, request, submittingRequestedInformation,
                    submittingLocationCorrection, areaReview.getMonitoringAreaWarning());
        }
        Order saved = orderRepository.save(order);
        if (pricingInputsChanged) checklistSnapshots.recalculate(saved);
        orderChanges.accept(new OrderChange(orderId, submittingRequestedInformation
                ? OrderChange.Kind.INFORMATION_SUBMITTED : OrderChange.Kind.ORDER_UPDATED));
        return toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public List<OrderCreateResponse> getPendingOrders() {
        return toResponses(orderRepository.findByOrderStatusInOrderByCreatedAtAsc(
                java.util.List.of(OrderStatus.PENDING, OrderStatus.UNDER_REVIEW)));
    }

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public List<OrderCreateResponse> getApprovedOrders() {
        return toResponses(orderRepository.findByOrderStatusOrderByCreatedAtAsc(OrderStatus.APPROVED));
    }

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public List<OrderCreateResponse> getManagedOrders(OrderStatus status) {
        List<Order> orders = status == null
                ? orderRepository.findAll(org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Direction.DESC, "createdAt"))
                : orderRepository.findByOrderStatusOrderByCreatedAtAsc(status).reversed();
        return toResponses(orders);
    }

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('CUSTOMER')")
    public List<OrderCreateResponse> getMyOrders(OrderStatus status) {
        User customer = authenticatedUserResolver.getCurrentUser();
        List<Order> orders = status == null
                ? orderRepository.findByCustomer_IdOrderByCreatedAtDesc(customer.getId())
                : orderRepository.findByCustomer_IdAndOrderStatusOrderByCreatedAtDesc(customer.getId(), status);

        return toResponses(orders);
    }


    private OrderCreateResponse toResponse(Order order) {
        var response = toResponses(List.of(order)).getFirst();
        if (OrderServiceReader.multiple(order)) {
            if (objectChecklistBridge != null && (response.getChecklistItems() == null || response.getChecklistItems().isEmpty())) {
                var ctx = objectChecklistBridge.syncAndResolve(order, true);
                var synced = checklistSnapshots.getByOrders(List.of(order.getId())).getOrDefault(order.getId(), List.of());
                response.setChecklistItems(synced);
                applyPublishedGuidance(response, publishedGuidanceByOrder(List.of(order)).get(order.getId()));
                synced.forEach(item -> objectChecklistBridge.enrichCustomer(item, ctx));
            }
            return response;
        }
        checklistSnapshots.enrichOrderResponse(order, response, true);
        return response;
    }


    private List<OrderCreateResponse> toResponses(List<Order> orders) {
        var views = serviceReader == null ? Map.<String,OrderServiceReader.View>of() : serviceReader.read(orders);
        var snapshots = checklistSnapshots.getByOrders(orders.stream().map(Order::getId).toList());
        var publishedGuidance = publishedGuidanceByOrder(orders);
        var single = orders.stream().filter(o -> !OrderServiceReader.multiple(o)).toList();
        var heads = scopeHistory != null && serviceReader != null
                ? serviceReader.singleHeads(single) : Map.<String, java.util.UUID>of();
        var responses = orders.stream().map(order -> {
            var response = orderMapper.toResponse(order);
            enrichCustomerProfile(response, order);
            if (OrderServiceReader.multiple(order)) {
                OrderServiceReader.apply(response, views.get(order.getId()));
                response.setChecklistRevision(order.getChecklistRevision());
                var orderItems = snapshots.getOrDefault(order.getId(), List.of());
                response.setChecklistItems(orderItems);
                applyPublishedGuidance(response, publishedGuidance.get(order.getId()));
                if (objectChecklistBridge != null && !orderItems.isEmpty()) {
                    var bridgeCtx = objectChecklistBridge.syncAndResolve(order, false);
                    orderItems.forEach(item -> objectChecklistBridge.enrichCustomer(item, bridgeCtx));
                }
            } else {
                response.setScopeRevisionId(heads.get(order.getId()));
                OrderServiceReader.single(response);
                response.setChecklistItems(snapshots.getOrDefault(order.getId(), List.of()));
                applyPublishedGuidance(response, publishedGuidance.get(order.getId()));
                checklistSnapshots.enrichOrderResponse(order, response, false);
            }
            if (order.getOrderStatus() == OrderStatus.APPROVED) {
                invoiceRepository.findByOrderId(order.getId()).ifPresentOrElse(invoice -> {
                    response.setDepositSatisfied(
                            invoice.getPaidAmount().compareTo(invoice.getDepositAmount()) >= 0);
                    response.setInvoicePaidInFull(invoice.getStatus()
                            == InvoiceStatus.PAID
                            && invoice.getRemainingAmount().signum() == 0);
                }, () -> {
                    response.setDepositSatisfied(false);
                    response.setInvoicePaidInFull(false);
                });
            }
            return response;
        }).toList();
        return managerReview == null ? responses : managerReview.summarize(responses);
    }

    /** Customer-facing requirements use published scope, never the Manager's mutable draft. */
    private Map<String, ChecklistGuidanceSnapshot> publishedGuidanceByOrder(
            List<Order> orders) {
        if (orders.isEmpty()) return Map.of();
        var byId = orders.stream().collect(Collectors.toMap(Order::getId, o -> o));
        var result = new HashMap<String, ChecklistGuidanceSnapshot>();
        var candidates = quoteRepository.findGuidanceQuotesForOrders(byId.keySet(), List.of(
                QuoteStatus.APPROVED,
                QuoteStatus.ACCEPTED_BY_CUSTOMER));
        // Accepted scope takes precedence over any later draft/published quote.
        for (var status : List.of(QuoteStatus.ACCEPTED_BY_CUSTOMER,
                QuoteStatus.APPROVED)) {
            for (var quote : candidates) {
                var order = byId.get(quote.getOrder().getId());
                long revision = order.getChecklistRevision() == 0 ? 1 : order.getChecklistRevision();
                if (quote.getStatus() != status || quote.getChecklistRevision() != revision
                        || quote.getChecklistGuidanceSnapshot() == null
                        || (status == QuoteStatus.APPROVED
                            && order.getOrderStatus() != OrderStatus.APPROVED)) continue;
                result.putIfAbsent(order.getId(), quote.getChecklistGuidanceSnapshot());
            }
        }
        return result;
    }

    private void applyPublishedGuidance(OrderCreateResponse response,
            ChecklistGuidanceSnapshot snapshot) {
        if (snapshot == null || response.getChecklistItems() == null) return;
        var guidanceByItem = snapshot.items().stream().collect(Collectors.toMap(
                ChecklistGuidanceSnapshot.Item::itemId, g -> g));
        for (var item : response.getChecklistItems()) {
            if (item.getSourceType() == OrderChecklistSourceType.SERVICE_TEMPLATE) continue;
            var guidance = guidanceByItem.get(item.getId());
            if (guidance == null || guidance.checklistRevision() != item.getChecklistRevision()) continue;
            item.setDescription(guidance.description());
            item.setExecutionSteps(guidance.executionSteps());
            item.setInputRequirements(guidance.inputRequirements());
            item.setExpectedOutputs(guidance.expectedOutputs());
            item.setGuidanceVersion(guidance.guidanceVersion());
            item.setGuidanceConfirmedVersion(guidance.guidanceVersion());
            item.setGuidanceReady(true);
        }
    }

    private void enrichCustomerProfile(OrderCreateResponse response, Order order) {
        if (order.getCustomer() == null || order.getCustomer().getId() == null) {
            return;
        }
        customerProfileRepository.findById(order.getCustomer().getId()).ifPresent(profile -> {
            response.setCustomerPhoneNumber(profile.getPhoneNumber());
            response.setCustomerAddress(profile.getAddress());
            response.setCustomerCompanyName(profile.getCompanyName());
            response.setCustomerCitizenIdentificationNumber(
                    profile.getCitizenIdentificationNumber());
            response.setCustomerCompanyTaxCode(profile.getCompanyTaxCode());
        });
    }

    static final int MAX_PERMIT_FILES = 3;
    static final long MAX_PERMIT_FILE_BYTES = 5L * 1024 * 1024;
    /** base64 inflates ~4/3; keep the stored string bounded too. */
    static final int MAX_PERMIT_DATA_URL_CHARS = 7_500_000;

    /**
     * A permit number alone is unverifiable: the customer must attach the permit file
     * and state until when it is valid, and that must cover the flight window.
     */
    private static void validatePermitEvidence(OrderCreateRequest request) {
        var documents = request.getPermitDocuments();
        if (documents == null || documents.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Attach the flight permit file when permitStatus is HAVE_PERMIT");
        }
        if (documents.size() > MAX_PERMIT_FILES) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "At most " + MAX_PERMIT_FILES + " permit files");
        }
        for (var document : documents) {
            String type = document.contentType() == null ? "" : document.contentType().toLowerCase();
            boolean allowedType = type.equals("application/pdf") || type.startsWith("image/");
            if (document.fileName() == null || document.fileName().isBlank() || !allowedType) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Permit files must be PDF or image");
            }
            if (document.sizeBytes() <= 0 || document.sizeBytes() > MAX_PERMIT_FILE_BYTES
                    || document.dataUrl() == null || document.dataUrl().isBlank()
                    || document.dataUrl().length() > MAX_PERMIT_DATA_URL_CHARS) {
                throw new ApiException(ErrorCode.INVALID_REQUEST, "Permit file is empty or larger than 5 MB");
            }
        }
        if (request.getPermitExpiresOn() == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "permitExpiresOn is required when permitStatus is HAVE_PERMIT");
        }
        if (request.getPermitExpiresOn().isBefore(request.getPreferredDateTo())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "The permit expires before the preferred flight date");
        }
    }

    /** Version recorded with the customer's acceptance of the terms and security commitment. */
    static final java.util.List<Integer> ALLOWED_RETENTION_DAYS = java.util.List.of(30);

    /** Keeps the customer's order of choice, drops duplicates, falls back to one default. */
    private String generateUniqueOrderCode() {
        for (int attempt = 0; attempt < 10; attempt++) {
            String orderCode = generateOrderCode();
            if (!orderRepository.existsByOrderCode(orderCode)) {
                return orderCode;
            }
        }
        throw new ApiException(ErrorCode.INVALID_REQUEST, "Unable to generate a unique order code");
    }

    private String generateOrderCode() {
        String datePart = LocalDate.now().format(ORDER_CODE_DATE_FORMATTER);
        String suffix = UUID.randomUUID().toString()
                .replace("-", "")
                .substring(0, 6)
                .toUpperCase();
        return "ORD-" + datePart + "-" + suffix;
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) return null;
        return value.strip();
    }

    private static void validateTimeWindow(java.time.LocalTime start, java.time.LocalTime end) {
        if (start == null || end == null || !end.isAfter(start)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "End time must be after start time");
        }
    }

    private static String validateFlightPurpose(String value) {
        String purpose = value == null ? "" : value.strip();
        if (purpose.isEmpty() || "OTHER".equals(purpose) || purpose.length() > 200) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Vui lòng nhập mục đích chuyến bay (tối đa 200 ký tự).");
        }
        return purpose;
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderCreateResponse updatePreferredSchedule(String orderId, java.time.LocalDate dateFrom,
            java.time.LocalDate dateTo, java.time.LocalTime startTime,
            java.time.LocalTime endTime) {
        if (dateFrom == null || dateTo == null || dateTo.isBefore(dateFrom)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "End date must be on or after start date");
        }
        validateTimeWindow(startTime, endTime);
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        if (order.getOrderStatus() != OrderStatus.APPROVED) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Only approved orders can be rescheduled");
        }
        var businessZone = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
        var newStart = dateFrom.atStartOfDay(businessZone).toInstant();
        var newEndExclusive = dateTo.plusDays(1).atStartOfDay(businessZone).toInstant();
        var conflicts = missionRepository.findAllByOrderIdForUpdateOrderById(orderId).stream()
                .filter(mission -> switch (mission.getStatus()) {
                    case CANCELLED, COMPLETED, FAILED -> false;
                    default -> true;
                })
                .filter(mission -> (mission.getScheduledStartAt() != null
                        && (mission.getScheduledStartAt().isBefore(newStart)
                                || !mission.getScheduledStartAt().isBefore(newEndExclusive)))
                        || (mission.getScheduledEndAt() != null
                                && (mission.getScheduledEndAt().isAfter(newEndExclusive)
                                        || !mission.getScheduledEndAt().isAfter(newStart))))
                .map(mission -> mission.getMissionCode() == null ? mission.getId() : mission.getMissionCode())
                .toList();
        if (!conflicts.isEmpty()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "Các nhiệm vụ sau nằm ngoài khoảng ngày mới: " + String.join(", ", conflicts)
                            + ". Hãy hủy các nhiệm vụ này trước khi dời lịch đơn hàng.");
        }
        order.setPreferredDateFrom(dateFrom);
        order.setPreferredDateTo(dateTo);
        order.setStartTime(startTime);
        order.setEndTime(endTime);
        return toResponse(orderRepository.save(order));
    }
}
