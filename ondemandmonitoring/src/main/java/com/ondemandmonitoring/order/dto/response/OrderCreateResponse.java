package com.ondemandmonitoring.order.dto.response;

import com.ondemandmonitoring.order.enums.OrderPermitStatus;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.enums.OrderCancellationReason;
import com.ondemandmonitoring.order.enums.ExecutionPlanStatus;
import com.ondemandmonitoring.order.enums.LegalReviewStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
@Schema(description = "Response object for created monitoring order")
public class OrderCreateResponse {

    String id;
    String orderCode;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    java.util.UUID scopeRevisionId;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    com.ondemandmonitoring.order.workflow.OrderWorkflow.View workflow;
    String customerId;
    String customerName;
    String customerEmail;
    String customerPhoneNumber;
    String customerAddress;
    String customerCompanyName;
    String customerCitizenIdentificationNumber;
    String customerCompanyTaxCode;

    // General Info
    String serviceId;
    com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Model serviceModel;
    com.ondemandmonitoring.order.objectservice.ObjectServiceContract.OrderServiceSummary serviceSummary;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    com.ondemandmonitoring.order.draft.ManagerScopeReview.Filters managerReview;
    String serviceName;
    String description;
    String flightPurpose;
    Double altitudeM;
    String siteContactName;
    String siteContactPhone;
    String accessNotes;
    OrderPermitStatus permitStatus;
    String permitNumber;
    LocalDate permitExpiresOn;
    List<com.ondemandmonitoring.order.dto.OrderPermitDocument> permitDocuments;
    com.ondemandmonitoring.order.enums.MonitoringRelationship monitoringRelationship;
    Boolean monitoringAuthorizationConfirmed;
    List<com.ondemandmonitoring.order.dto.OrderAuthorizationDocument> monitoringAuthorizationDocuments;
    Boolean permitRequired;
    String permitZoneName;

    // Location Info
    String address;
    Double longitude;
    Double latitude;
    Double radiusM;
    Map<String, Object> coverageArea;

    // Schedule Info
    LocalDate preferredDateFrom;
    LocalDate preferredDateTo;
    java.time.LocalTime preferredTimeStart;
    java.time.LocalTime preferredTimeEnd;

    // Retention & terms
    Integer dataRetentionDays;
    Instant resultExpiresAt;
    Instant termsAcceptedAt;
    com.ondemandmonitoring.order.policy.OrderPolicyReceipt policyAcceptance;

    // Status & Review Info
    OrderStatus orderStatus;
    OrderCancellationReason cancellationReason;
    String cancellationNote;
    long executionPlanRevision;
    ExecutionPlanStatus executionPlanStatus;
    String rejectReason;
    String requestedUpdateScope;
    String reviewById;
    String reviewByName;
    Instant reviewAt;
    Instant informationSubmittedAt;
    LegalReviewStatus legalReviewStatus;
    /** Customer-facing payment milestone for approved orders; null before approval. */
    Boolean depositSatisfied;
    /** True when the order invoice has been paid in full. */
    Boolean invoicePaidInFull;
    String flightAreaReviewReason;
    String flightAreaReviewNote;
    String monitoringAreaWarning;
    Boolean requestedScopeFeasible;
    String flightAreaReviewedById;
    String flightAreaReviewedByName;
    Instant flightAreaReviewedAt;

    // Deliverables
    List<OrderDeliverableResponse> deliverables;

    List<CustomerOrderChecklistItemResponse> checklistItems;
    Instant checklistSnapshotAt;
    long checklistRevision;
    boolean canEditChecklist;
    String checklistEditBlockedReason;

    Instant createdAt;
    Instant updatedAt;
}
