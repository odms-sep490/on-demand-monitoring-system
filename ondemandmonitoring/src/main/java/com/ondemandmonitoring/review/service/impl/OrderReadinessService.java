package com.ondemandmonitoring.review.service.impl;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.review.domain.OrderReviewRecord;
import com.ondemandmonitoring.review.domain.ReviewRegionPolicy;
import com.ondemandmonitoring.review.dto.request.ManualCriterionRequest;
import com.ondemandmonitoring.review.dto.response.OrderReadinessResponse;
import com.ondemandmonitoring.review.enums.CriterionResult;
import com.ondemandmonitoring.review.enums.ReadinessRecommendation;
import com.ondemandmonitoring.review.enums.ReviewCriterionCode;
import com.ondemandmonitoring.review.enums.ReviewCriterionType;
import com.ondemandmonitoring.review.repository.OrderReviewRecordRepository;
import com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository;
import com.ondemandmonitoring.review.service.IOrderReadinessService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderReadinessService implements IOrderReadinessService {

    private final com.ondemandmonitoring.review.service.CriterionCatalogService catalog;
    private final com.ondemandmonitoring.review.repository.CustomCriterionAnswerRepository customAnswers;
    private final OrderRepository orders;
    private final OrderReviewRecordRepository records;
    private final AuthenticatedUserResolver currentUser;
    private final ReviewRegionPolicyRepository regionPolicies;

    @Override
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderReadinessResponse evaluate(String orderId) {
        Order order = orders.findById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        return build(order);
    }

    @Override
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderReadinessResponse answer(String orderId, ReviewCriterionCode code, ManualCriterionRequest request) {
        if (!code.isActive() || catalog.list().stream().noneMatch(d -> d.active() && d.code().equals(code.name()))) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Criterion is no longer used: " + code);
        }
        if (code.getType() != ReviewCriterionType.MANUAL) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Criterion is computed by the system: " + code);
        }
        if (request.result() == CriterionResult.PENDING
                || (request.result() == CriterionResult.WARN && code != ReviewCriterionCode.RISK_LEVEL)) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Choose PASS or FAIL");
        }
        String note = trimToNull(request.note());
        if (request.result() == CriterionResult.FAIL && note == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "A reason is required when a criterion fails");
        }
        Order order = orders.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        if (!OrderStatus.UNDER_REVIEW.equals(order.getOrderStatus())) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Order is no longer under review");
        }
        OrderReviewRecord record = records.findByOrderIdAndCode(orderId, code)
                .orElseThrow(() -> new ApiException(
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "Review criterion record not found for order " + orderId + ": " + code));
        record.setType(ReviewCriterionType.MANUAL);
        record.setResult(request.result());
        record.setNote(note);
        record.setDecidedBy(currentUser.getCurrentUser());
        record.setDecidedAt(Instant.now());
        records.saveAndFlush(record);
        return build(order);
    }

    @Override
    @Transactional
    public void requireApprovable(String orderId) {
        Order order = orders.findById(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found: " + orderId));
        if (order.getOrderStatus() == OrderStatus.REJECTED || order.getOrderStatus() == OrderStatus.CANCELLED) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Order was rejected or cancelled");
        }
        java.util.Optional<ReviewRegionPolicy> policy = findPolicy(order);
        OrderReadinessResponse readiness = build(order);
        if (policy.map(ReviewRegionPolicy::isEnforceReview).orElse(true) && !readiness.canApprove()) {
            throw new ApiException(ErrorCode.ORDER_REVIEW_INCOMPLETE,
                    String.join("; ", readiness.blockingReasons()));
        }
    }

    // ---------------------------------------------------------------------

    private OrderReadinessResponse build(Order order) {
        Map<ReviewCriterionCode, OrderReviewRecord> manual = new EnumMap<>(ReviewCriterionCode.class);
        for (OrderReviewRecord record : records.findByOrderId(order.getId())) {
            if (record.getType() == ReviewCriterionType.MANUAL) manual.put(record.getCode(), record);
        }
        List<OrderReadinessResponse.Criterion> criteria = new ArrayList<>();
        List<String> blocking = new ArrayList<>();
        boolean anyConcern = false;
        var definitions = catalog.list().stream().filter(d -> d.active()).toList();
        for (ReviewCriterionCode code : ReviewCriterionCode.values()) {
            var definition = definitions.stream().filter(d -> d.code().equals(code.name())).findFirst().orElse(null);
            if (!code.isActive() || definition == null) continue;
            OrderReadinessResponse.Criterion criterion = manual(code, manual.get(code));
            criterion = new OrderReadinessResponse.Criterion(code.name(), criterion.type(), definition.title(),
                    definition.description(), definition.required(), criterion.result(), criterion.reason(),
                    criterion.note(), criterion.decidedByName(), criterion.decidedAt());
            criteria.add(criterion);
            if (criterion.required()) {
                if (criterion.result() == CriterionResult.FAIL) {
                    blocking.add(criterion.title() + ": " + describe(criterion));
                } else if (criterion.result() == CriterionResult.PENDING) {
                    blocking.add(criterion.title() + ": manager chưa xác nhận");
                }
            }
            if (criterion.result() == CriterionResult.WARN || criterion.result() == CriterionResult.FAIL) {
                anyConcern = true;
            }
        }
        for (var definition : definitions) {
            if (!definition.code().startsWith("CUSTOM_")) continue;
            var answer = customAnswers.findByOrderIdAndCode(order.getId(), definition.code()).orElse(null);
            var result = answer == null ? CriterionResult.PENDING : answer.getResult();
            criteria.add(new OrderReadinessResponse.Criterion(definition.code(), ReviewCriterionType.MANUAL,
                    definition.title(), definition.description(), definition.required(), result, null,
                    answer == null ? null : answer.getNote(),
                    answer == null ? null : answer.getActorName(), answer == null ? null : answer.getDecidedAt()));
            if (definition.required() && result != CriterionResult.PASS) {
                blocking.add(definition.title() + ": chưa đạt");
            }
            if (result == CriterionResult.FAIL) anyConcern = true;
        }
        boolean pendingRequired = criteria.stream()
                .anyMatch(c -> c.required() && c.result() == CriterionResult.PENDING);
        boolean failedRequired = criteria.stream()
                .anyMatch(c -> c.required() && c.result() == CriterionResult.FAIL);
        ReadinessRecommendation recommendation = failedRequired ? ReadinessRecommendation.REQUEST_INFO_OR_REJECT
                : pendingRequired ? ReadinessRecommendation.COMPLETE_REVIEW
                : anyConcern ? ReadinessRecommendation.APPROVE_WITH_NOTES
                : ReadinessRecommendation.APPROVE;
        return new OrderReadinessResponse(order.getId(), criteria, blocking.isEmpty(), blocking, recommendation);
    }

    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public OrderReadinessResponse answerCustom(String orderId, String code, ManualCriterionRequest request) {
        if (!code.startsWith("CUSTOM_")) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Criterion is not custom");
        }
        catalog.active(code);
        if (request.result() != CriterionResult.PASS && request.result() != CriterionResult.FAIL) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Choose PASS or FAIL");
        }
        String note = trimToNull(request.note());
        if (request.result() == CriterionResult.FAIL && note == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "A reason is required");
        }
        Order order = orders.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Order not found"));
        if (order.getOrderStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Order is no longer under review");
        }
        var row = customAnswers.findByOrderIdAndCode(orderId, code)
                .orElseGet(com.ondemandmonitoring.review.domain.CustomCriterionAnswer::new);
        row.setOrderId(orderId);
        row.setCode(code);
        row.setResult(request.result());
        row.setNote(note);
        row.setActorName(currentUser.getCurrentUser().getFullName());
        row.setDecidedAt(Instant.now());
        customAnswers.saveAndFlush(row);
        return build(order);
    }

    private OrderReadinessResponse.Criterion manual(ReviewCriterionCode code, OrderReviewRecord record) {
        return new OrderReadinessResponse.Criterion(code, code.getType(), code.getTitle(), code.getDescription(),
                code.isRequired(),
                record == null ? CriterionResult.PENDING : record.getResult(),
                null,
                record == null ? null : record.getNote(),
                record == null || record.getDecidedBy() == null ? null : record.getDecidedBy().getFullName(),
                record == null ? null : record.getDecidedAt());
    }

    private static String describe(OrderReadinessResponse.Criterion criterion) {
        if (criterion.reason() != null) return criterion.reason();
        return criterion.note() != null ? criterion.note() : "không đạt";
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private java.util.Optional<ReviewRegionPolicy> findPolicy(Order order) {
        if (order.getPoint() == null) return java.util.Optional.empty();
        return regionPolicies.findAllByActiveTrueOrderByPriorityDescCodeAsc().stream()
                .filter(policy -> policy.getServiceArea() != null)
                .filter(policy -> policy.getServiceArea().covers(order.getPoint()))
                .filter(policy -> order.getTargetArea() == null || policy.getServiceArea().covers(order.getTargetArea()))
                .findFirst();
    }
}
