package com.ondemandmonitoring.order.domain;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.order.enums.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ChecklistReviewPolicyTest {
    Order order = new Order();
    OrderChecklistItem row(String id, ChecklistReviewStatus status) {
        order.setId("order"); var item = new OrderChecklistItem(); item.setId(id); item.setOrder(order);
        item.setReviewStatus(status); item.setChecklistRevision(1); return item;
    }
    @Test void rejectedRequiresReason() {
        var item = row("custom", ChecklistReviewStatus.ADDITIONAL);
        assertThatThrownBy(() -> ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.REJECTED, " ", null, List.of(item)))
                .isInstanceOf(ApiException.class);
        ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.REJECTED, "Cannot perform", null, List.of(item));
    }
    @Test void duplicateCannotReferenceSelfUnreviewedExcludedOtherOrderOrOldRevision() {
        var item = row("custom", ChecklistReviewStatus.ADDITIONAL);
        var target = row("original", ChecklistReviewStatus.INCLUDED);
        for (var invalid : java.util.Arrays.asList(null, item))
            assertThatThrownBy(() -> ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.DUPLICATE, null, invalid, List.of(item,target))).isInstanceOf(ApiException.class);
        for (var status : List.of(ChecklistReviewStatus.PENDING, ChecklistReviewStatus.DUPLICATE, ChecklistReviewStatus.REJECTED)) {
            target.setReviewStatus(status);
            assertThatThrownBy(() -> ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.DUPLICATE, null, target, List.of(item,target))).isInstanceOf(ApiException.class);
        }
        target.setReviewStatus(ChecklistReviewStatus.INCLUDED); target.setChecklistRevision(2);
        assertThatThrownBy(() -> ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.DUPLICATE, null, target, List.of(item,target))).isInstanceOf(ApiException.class);
        target.setChecklistRevision(1); var foreign = new Order(); foreign.setId("other"); target.setOrder(foreign);
        assertThatThrownBy(() -> ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.DUPLICATE, null, target, List.of(item,target))).isInstanceOf(ApiException.class);
    }
    @Test void contentDuplicatesMayHaveDifferentMediaTypesQuantitiesAndMinimums() {
        var item = row("custom", ChecklistReviewStatus.ADDITIONAL);
        item.setRequestedImageCount(5); item.setMinimumImageCount(5); item.setMinimumEvidenceCount(5);
        item.setRequiredEvidenceType(RequiredEvidenceType.IMAGE);
        var target = row("original", ChecklistReviewStatus.INCLUDED);
        target.setRequestedVideoCount(1); target.setMinimumVideoCount(1);
        target.setRequiredEvidenceType(RequiredEvidenceType.VIDEO);
        ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.DUPLICATE, null, target, List.of(item,target));
        target.setRequestedVideoCount(0); target.setMinimumVideoCount(0);
        target.setRequestedImageCount(4); target.setMinimumImageCount(4);
        target.setRequiredEvidenceType(RequiredEvidenceType.IMAGE);
        ChecklistReviewPolicy.validate(item, ChecklistReviewStatus.DUPLICATE, null, target, List.of(item,target));
        assertThat(item.getRequestedImageCount()).isEqualTo(5);
        assertThat(target.getRequestedImageCount()).isEqualTo(4);
    }
    @Test void cannotExcludeAnOriginalReferencedByDuplicateRequests() {
        var item = row("custom", ChecklistReviewStatus.DUPLICATE);
        var target = row("original", ChecklistReviewStatus.INCLUDED);
        item.setDuplicateOfItem(target);
        assertThatThrownBy(() -> ChecklistReviewPolicy.validate(target, ChecklistReviewStatus.REJECTED, "No", null, List.of(item,target))).isInstanceOf(ApiException.class);
    }
}
