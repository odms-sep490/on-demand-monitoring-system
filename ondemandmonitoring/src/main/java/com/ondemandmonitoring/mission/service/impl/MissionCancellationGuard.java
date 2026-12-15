package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.enums.*;
import com.ondemandmonitoring.mission.repository.MissionRepository;
import com.ondemandmonitoring.mission.repository.MissionResultRepository;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.enums.*;
import java.util.Set;

/**
 * Shared existing cancellation preconditions for locked commands and
 * non-mutating capability reads.
 */
final class MissionCancellationGuard {
    private static final Set<MissionStatus> UNSTARTED_STATUSES = Set.of(
            MissionStatus.PLANNING,
            MissionStatus.PENDING_CONFIRMATION,
            MissionStatus.READY);

    private MissionCancellationGuard() {
    }

    static void requireAllowed(String orderId, Order order, Mission mission, long expectedRevision,
            MissionResultRepository results, MissionRepository missions) {
        if (!orderId.equals(mission.getOrder().getId()))
            throw new ApiException(ErrorCode.MISSION_CANCELLATION_NOT_ALLOWED);
        if (mission.getStatus() == MissionStatus.CANCELLED || mission.getCancellationAt() != null)
            throw new ApiException(ErrorCode.MISSION_ALREADY_CANCELLED);
        if (mission.getActualStartAt() != null || !UNSTARTED_STATUSES.contains(mission.getStatus()))
            throw new ApiException(ErrorCode.MISSION_CANCELLATION_NOT_ALLOWED,
                    "Chỉ có thể hủy nhiệm vụ trước khi bắt đầu thực hiện.");
        if (order.getOrderStatus() != OrderStatus.APPROVED && order.getOrderStatus() != OrderStatus.IN_PROGRESS
                && !(order.getOrderStatus() == OrderStatus.COMPLETED && mission.getPurpose() == MissionPurpose.REWORK
                && (mission.getResultRevisionCaseId() != null || mission.getInspectionCorrection() != null)))
            throw new ApiException(ErrorCode.MISSION_CANCELLATION_NOT_ALLOWED);
        if (order.getExecutionPlan().getStatus() != ExecutionPlanStatus.FINALIZED)
            throw new ApiException(ErrorCode.EXECUTION_PLAN_NOT_FINALIZED);
        if (order.getExecutionPlan().getRevision() != expectedRevision || order.getExecutionPlan().getRevision() == Long.MAX_VALUE)
            throw new ApiException(ErrorCode.EXECUTION_PLAN_REVISION_CONFLICT);
        if (results.existsByMissionIdAndApprovalStatus(mission.getId(), MissionResultApprovalStatus.APPROVED))
            throw new ApiException(ErrorCode.MISSION_RESULT_ALREADY_APPROVED);
    }
}
