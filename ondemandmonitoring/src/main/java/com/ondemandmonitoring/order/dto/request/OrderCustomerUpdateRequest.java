package com.ondemandmonitoring.order.dto.request;

import com.ondemandmonitoring.order.enums.*;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Customer-editable fields while an Order is still under review. */
public record OrderCustomerUpdateRequest(
        @Size(max = 4000) String description,
        @Size(max = 2000) String address,
        @DecimalMin("-180") @DecimalMax("180") Double longitude,
        @DecimalMin("-90") @DecimalMax("90") Double latitude,
        @DecimalMin("50") @DecimalMax("5000") Double radiusM,
        Map<String, Object> coverageArea,
        OrderUsagePurpose usagePurpose,
        OrderFlightPurpose flightPurpose,
        @Size(max = 200) String otherFlightPurpose,
        @DecimalMin("10") @DecimalMax("120") Double altitudeM,
        @Size(max = 120) String siteContactName,
        @Pattern(regexp = "^$|^[+0-9 ().-]{8,20}$") String siteContactPhone,
        @Size(max = 1000) String accessNotes,
        MonitoringRelationship monitoringRelationship,
        Boolean monitoringAuthorizationConfirmed,
        OrderPermitStatus permitStatus,
        @Size(max = 80) String permitNumber,
        LocalDate permitExpiresOn,
        LocalDate preferredDateFrom,
        LocalDate preferredDateTo,
        @Size(max = 5) List<@NotNull OrderResultFormat> resultFormats,
        @Size(max = 3) List<@NotNull OrderDeliveryMethod> deliveryMethods,
        Integer dataRetentionDays,
        /** Optional files appended to the existing site/authorization documents. */
        @Size(max = 10) List<com.ondemandmonitoring.order.dto.OrderAuthorizationDocument> monitoringAuthorizationDocuments,
        @Size(max = 10) List<@NotNull Map<String, Object>> customerAttachments,
        @Size(max = 5) List<@NotNull Map<String, Object>> areaFiles,
        @Size(max = 100) List<@NotBlank String> removedAreaFileNames,
        @Size(max = 10) List<@NotBlank String> removedAuthorizationDocumentIds) {}
