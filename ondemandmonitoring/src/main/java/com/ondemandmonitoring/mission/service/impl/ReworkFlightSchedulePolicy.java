package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.enums.MissionPurpose;
import java.time.Duration;
import java.time.Instant;

/** Rework and supplemental flights no longer require a seven-day flight permit lead time. */
public final class ReworkFlightSchedulePolicy {
    public static final Duration PERMIT_LEAD_TIME = Duration.ZERO;

    private ReworkFlightSchedulePolicy() {}

    public static void requireLeadTime(Mission mission, Instant start, Instant finalizedAt) {
        if (mission.getPurpose() != MissionPurpose.REWORK) return;
        requireLeadTime(start, finalizedAt);
    }

    public static void requireLeadTime(Instant start, Instant finalizedAt) {
        if (start == null) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Flight start time is required");
        }
    }

    public static void requireReschedule(Mission mission, Instant start, Instant now) {
        Instant anchor = mission.getPlanningFinalizedAt() != null ? mission.getPlanningFinalizedAt() : now;
        requireLeadTime(mission, start, anchor);
    }
}
