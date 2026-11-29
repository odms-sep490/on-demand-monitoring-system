package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.enums.MissionPurpose;
import java.time.Duration;
import java.time.Instant;

/** Both customer rework and inspector supplemental flights need seven full days for a new permit. */
public final class ReworkFlightSchedulePolicy {
    public static final Duration PERMIT_LEAD_TIME = Duration.ofDays(7);

    private ReworkFlightSchedulePolicy() {}

    public static void requireLeadTime(Mission mission, Instant start, Instant finalizedAt) {
        if (mission.getPurpose() != MissionPurpose.REWORK) return;
        requireLeadTime(start, finalizedAt);
    }

    public static void requireLeadTime(Instant start, Instant finalizedAt) {
        if (start == null || start.isBefore(finalizedAt.plus(PERMIT_LEAD_TIME))) {
            throw new ApiException(ErrorCode.MISSION_PERMIT_LEAD_TIME_REQUIRED);
        }
    }

    public static void requireReschedule(Mission mission, Instant start, Instant now) {
        // Legacy finalized missions have no reliable anchor: new schedule edits require a fresh lead time.
        Instant anchor = mission.getPlanningFinalizedAt() != null ? mission.getPlanningFinalizedAt() : now;
        requireLeadTime(mission, start, anchor);
    }
}
