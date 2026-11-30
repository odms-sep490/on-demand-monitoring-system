package com.ondemandmonitoring.order.domain;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.enums.ChecklistReviewStatus;
import java.util.List;
import java.util.Objects;

/** Shared commercial scope policy; a zero price never implies exclusion from execution. */
public final class ChecklistReviewPolicy {
    private ChecklistReviewPolicy() {}

    public static boolean executable(OrderChecklistItem item) {
        return item.getReviewStatus() != ChecklistReviewStatus.DUPLICATE
                && item.getReviewStatus() != ChecklistReviewStatus.REJECTED;
    }

    public static void requireExecutable(OrderChecklistItem item) {
        if (!executable(item)) invalid("Duplicate or rejected requests cannot be assigned to a mission");
    }

    public static void validate(OrderChecklistItem item, ChecklistReviewStatus status, String reason,
            OrderChecklistItem target, List<OrderChecklistItem> currentItems) {
        if (status == ChecklistReviewStatus.REJECTED && (reason == null || reason.isBlank()))
            invalid("A rejection reason is required");
        if (status == ChecklistReviewStatus.DUPLICATE) {
            if (target == null || Objects.equals(item.getId(), target.getId())
                    || !Objects.equals(item.getOrder().getId(), target.getOrder().getId())
                    || item.getChecklistRevision() != target.getChecklistRevision()
                    || (target.getReviewStatus() != ChecklistReviewStatus.INCLUDED
                        && target.getReviewStatus() != ChecklistReviewStatus.ADDITIONAL))
                throw new ApiException(ErrorCode.CHECKLIST_DUPLICATE_TARGET_INVALID);
            // The Manager classifies duplicated content; media requirements do not decide duplication.
        } else if (target != null) {
            invalid("Only duplicate requests can reference an original checklist");
        }
        if ((status == ChecklistReviewStatus.DUPLICATE || status == ChecklistReviewStatus.REJECTED)
                && currentItems.stream().anyMatch(other -> other.getReviewStatus() == ChecklistReviewStatus.DUPLICATE
                    && other.getDuplicateOfItem() != null
                    && Objects.equals(other.getDuplicateOfItem().getId(), item.getId())))
            throw new ApiException(ErrorCode.CHECKLIST_DUPLICATE_ORIGINAL_REFERENCED);
    }

    private static void invalid(String message) {
        throw new ApiException(ErrorCode.ORDER_CHECKLIST_REVIEW_INVALID, message);
    }
}
