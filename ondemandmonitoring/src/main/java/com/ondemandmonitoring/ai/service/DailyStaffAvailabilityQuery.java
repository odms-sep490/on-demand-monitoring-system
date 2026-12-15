package com.ondemandmonitoring.ai.service;

import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.ResourceRef;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Queries PostgreSQL directly for daily available flight-crew staff members across a date range,
 * applying both active {@code resource_time_locks} and {@code user_schedules} rules
 * (LEAVE/busy sessions, other MISSION schedules, MAINTENANCE/OTHER blocks, and SHIFT/ON_CALL coverage).
 */
@Repository
@RequiredArgsConstructor
public class DailyStaffAvailabilityQuery {
    static final String SQL = """
            WITH days AS (
                SELECT
                    d::date AS slot_date,
                    ((d::date + CAST(:startTime AS time)) AT TIME ZONE :tz) AS slot_start,
                    ((d::date + CAST(:endTime AS time)) AT TIME ZONE :tz) AS slot_end
                FROM generate_series(CAST(:fromDate AS date), CAST(:toDate AS date), interval '1 day') AS d
            ),
            active_staff AS (
                SELECT u.id, u.full_name
                FROM users u
                JOIN roles r ON r.role_id = u.role_id
                WHERE u.is_active = TRUE
                  AND u.office_maintenance = FALSE
                  AND r.code = 'STAFF'
                  AND r.is_active = TRUE
            )
            SELECT
                days.slot_date,
                string_agg(s.id::text || chr(9) || s.full_name, chr(10) ORDER BY s.full_name) AS staff
            FROM days
            LEFT JOIN active_staff s
              ON NOT EXISTS (
                  SELECT 1
                  FROM resource_time_locks l
                  WHERE l.resource_id = s.id
                    AND (l.resource_type IS NULL OR l.resource_type = 'STAFF')
                    AND l.released_at IS NULL
                    AND l.mission_id <> :missionId
                    AND l.start_time < days.slot_end
                    AND l.end_time > days.slot_start
              )
             AND NOT EXISTS (
                  SELECT 1
                  FROM user_schedules us
                  WHERE us.staff_id = s.id
                    AND us.status NOT IN ('CANCELLED', 'COMPLETED')
                    AND us.schedule_type NOT IN ('SHIFT', 'ON_CALL')
                    AND (us.schedule_type <> 'MISSION' OR us.reference_id IS DISTINCT FROM :missionId)
                    AND us.start_time < days.slot_end
                    AND us.end_time > days.slot_start
              )
             AND (
                  NOT EXISTS (
                      SELECT 1
                      FROM user_schedules sh
                      WHERE sh.staff_id = s.id
                        AND sh.status NOT IN ('CANCELLED', 'COMPLETED')
                        AND sh.schedule_type IN ('SHIFT', 'ON_CALL')
                  )
                  OR EXISTS (
                      SELECT 1
                      FROM user_schedules sh
                      WHERE sh.staff_id = s.id
                        AND sh.status NOT IN ('CANCELLED', 'COMPLETED')
                        AND sh.schedule_type IN ('SHIFT', 'ON_CALL')
                        AND sh.start_time <= days.slot_start
                        AND sh.end_time >= days.slot_end
                  )
              )
            GROUP BY days.slot_date
            ORDER BY days.slot_date
            """;

    private final NamedParameterJdbcTemplate db;

    public Map<LocalDate, List<ResourceRef>> findDailyAvailableStaff(
            String missionId,
            LocalDate fromDate,
            LocalDate toDate,
            LocalTime startTime,
            LocalTime endTime,
            ZoneId zone) {
        if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            return Map.of();
        }

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("missionId", missionId)
                .addValue("fromDate", fromDate)
                .addValue("toDate", toDate)
                .addValue("startTime", startTime)
                .addValue("endTime", endTime)
                .addValue("tz", zone.getId());

        Map<LocalDate, List<ResourceRef>> byDate = new LinkedHashMap<>();
        db.query(SQL, params, rs -> {
            LocalDate slotDate = rs.getObject("slot_date", LocalDate.class);
            String staff = rs.getString("staff");
            if (slotDate != null) {
                byDate.put(slotDate, ResourceRefRows.parse(staff));
            }
        });
        return byDate;
    }
}
