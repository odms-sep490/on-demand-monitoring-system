package com.ondemandmonitoring.order.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.ChecklistPricingStatus;
import com.ondemandmonitoring.order.enums.ChecklistReviewStatus;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class OrderChecklistItemMapperTest {
    private final OrderChecklistItemMapper mapper = new OrderChecklistItemMapperImpl();

    @Test
    void customerProjectionIncludesRejectionReasonWithoutAQuotedPrice() {
        OrderChecklistItem item = new OrderChecklistItem();
        item.setSourceType(OrderChecklistSourceType.CUSTOMER_CUSTOM);
        item.setReviewStatus(ChecklistReviewStatus.REJECTED);
        item.setPricingStatus(ChecklistPricingStatus.REJECTED);
        item.setManagerNote("Outside the supported service scope");
        item.setFinalAmount(BigDecimal.ZERO);

        var response = mapper.toCustomerResponse(item);

        assertThat(response.getReviewStatus()).isEqualTo(ChecklistReviewStatus.REJECTED);
        assertThat(response.getRejectionReason()).isEqualTo("Outside the supported service scope");
        assertThat(response.isPriceAvailable()).isFalse();
        assertThat(response.getApprovedPrice()).isNull();
    }

    @Test
    void customerProjectionDoesNotExposeManagerNotesForNonRejectedItems() {
        OrderChecklistItem item = new OrderChecklistItem();
        item.setSourceType(OrderChecklistSourceType.CUSTOMER_CUSTOM);
        item.setReviewStatus(ChecklistReviewStatus.ADDITIONAL);
        item.setPricingStatus(ChecklistPricingStatus.APPROVED);
        item.setManagerNote("Internal review note");
        item.setFinalAmount(new BigDecimal("250000"));

        var response = mapper.toCustomerResponse(item);

        assertThat(response.getRejectionReason()).isNull();
        assertThat(response.getApprovedPrice()).isEqualByComparingTo("250000");
    }
}
