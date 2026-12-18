package com.ondemandmonitoring.mission.service.impl;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.mission.domain.*;
import com.ondemandmonitoring.mission.enums.LockStatus;
import com.ondemandmonitoring.mission.repository.ResourceTimeLockRepository;
import com.ondemandmonitoring.mission.service.IResourceReservationService;
import com.ondemandmonitoring.resourcelifecycle.service.ResourceEligibilityService;
import com.ondemandmonitoring.userschedule.enums.UserScheduleStatus;
import com.ondemandmonitoring.userschedule.enums.UserScheduleType;
import com.ondemandmonitoring.userschedule.repository.UserScheduleRepository;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Half-open [start,end) reservations. Reservation writes validate overlap without acquiring row locks. */
@Service
@RequiredArgsConstructor(onConstructor_ = @Autowired)
@Transactional(propagation = Propagation.MANDATORY)
public class ResourceReservationServiceImpl implements IResourceReservationService {
    private final JdbcTemplate jdbc;
    private final ResourceTimeLockRepository locks;
    private final UserScheduleRepository schedules;
    private final com.ondemandmonitoring.user.service.AuthenticatedUserResolver actor;

    @Autowired(required = false)
    private ResourceEligibilityService resourceEligibilityService;

    @Override
    public void lockResources(Collection<String> ids) {
        for (String id : new TreeSet<>(ids)) {
            if (id == null || id.isBlank()) throw new ApiException(ErrorCode.INVALID_REQUEST);
            jdbc.update("insert into resource_reservation_mutex(resource_id) values (?) on conflict do nothing", id);
            jdbc.queryForObject("select resource_id from resource_reservation_mutex where resource_id=? for update", String.class, id);
        }
    }

    @Override
    public void reserve(Mission mission, String id, boolean staff) {
        reserveAll(mission, Map.of(id, staff));
    }

    @Override public void lockMissionResources(String missionId, Collection<String> additional) {
        var ids = new TreeSet<>(additional);
        for (var lock : locks.findByMissionId(missionId)) ids.add(lock.getResourceId());
        lockResources(ids);
    }

    @Override public void reserveAll(Mission mission, Map<String, Boolean> requested) {
        var sorted = new TreeMap<>(requested);
        // Concurrent inserts can deadlock inside the exclusion constraint, even for one resource.
        // Serialize in a stable order before the overlap read, without creating mutex rows.
        sorted.keySet().forEach(id -> locks.lockReservationKey("mission:reservation:" + id));
        sorted.keySet().forEach(id -> validate(id, mission.getId(), mission.getScheduledStartAt(), mission.getScheduledEndAt()));
        sorted.forEach((id, staff) -> {
            if (Boolean.TRUE.equals(staff)) ensureStaffNotBusy(id, mission.getScheduledStartAt(), mission.getScheduledEndAt());
            if (resourceEligibilityService != null) {
                resourceEligibilityService.requireResourceEligibleForMission(
                        id, Boolean.TRUE.equals(staff), mission.getScheduledStartAt(), mission.getScheduledEndAt(), mission.getId());
            }
        });
        try {
            sorted.forEach((id, staff) -> {
                if (locks.findAllByResourceIdAndMissionId(id, mission.getId()).stream().noneMatch(l -> l.getReleasedAt() == null))
                    locks.saveAndFlush(ResourceTimeLock.builder().resourceId(id).mission(mission)
                            .startTime(mission.getScheduledStartAt()).endTime(mission.getScheduledEndAt())
                            .resourceType(staff ? "STAFF" : "DEVICE").reservedBy(actor.getCurrentUserId()).lockStatus(LockStatus.HARD_LOCK).build());
            });
        } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
            throw new ApiException(ErrorCode.RESOURCE_TIME_CONFLICT);
        }
    }

    private void validate(String id, String missionId, Instant start, Instant end) {
        if (start == null || end == null || !start.isBefore(end)) throw new ApiException(ErrorCode.INVALID_REQUEST);
        if (locks.existsActiveOverlap(id, missionId, start, end)) throw new ApiException(ErrorCode.RESOURCE_TIME_CONFLICT);
    }

    /** Staff can only hold a mission slot they have not self-declared busy (LEAVE) for. */
    private void ensureStaffNotBusy(String staffId, Instant start, Instant end) {
        boolean busy = !schedules.findByStaffIdInAndScheduleTypeAndStatusNotInAndStartTimeLessThanAndEndTimeGreaterThan(
                List.of(staffId), UserScheduleType.LEAVE,
                Set.of(UserScheduleStatus.CANCELLED, UserScheduleStatus.COMPLETED), end, start).isEmpty();
        if (busy) throw new ApiException(ErrorCode.STAFF_BUSY_IN_SLOT);
    }

    @Override
    public void revalidateSchedule(Mission mission, Instant start, Instant end) {
        var active = locks.findByMissionId(mission.getId()).stream().filter(l -> l.getReleasedAt() == null).toList();
        for (var lock : active) validate(lock.getResourceId(), mission.getId(), start, end);
        for (var lock : active) if ("STAFF".equals(lock.getResourceType())) ensureStaffNotBusy(lock.getResourceId(), start, end);
        if (resourceEligibilityService != null) {
            for (var lock : active) {
                resourceEligibilityService.requireResourceEligibleForMission(
                        lock.getResourceId(), "STAFF".equals(lock.getResourceType()), start, end, mission.getId());
            }
        }
        for (var lock : active) { lock.setStartTime(start); lock.setEndTime(end); }
        try { locks.saveAllAndFlush(active); }
        catch (org.springframework.dao.DataIntegrityViolationException conflict) { throw new ApiException(ErrorCode.RESOURCE_TIME_CONFLICT); }
    }

    @Override public void release(String missionId, String reason) { releaseRows(locks.findByMissionId(missionId), reason); }
    @Override public void releaseResource(String missionId, String id, String reason) {
        releaseRows(locks.findAllByResourceIdAndMissionId(id, missionId), reason);
    }
    private void releaseRows(List<ResourceTimeLock> rows, String reason) {
        Instant now = Instant.now();
        for (var lock : rows) if (lock.getReleasedAt() == null) {
            lock.setReleasedAt(now); lock.setReleaseReason(reason); lock.setReleasedBy(actor.getCurrentUserId());
        }
        locks.saveAllAndFlush(rows);
    }
}
