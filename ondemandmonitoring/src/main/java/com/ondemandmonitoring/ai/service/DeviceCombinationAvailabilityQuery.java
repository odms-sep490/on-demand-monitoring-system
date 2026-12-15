package com.ondemandmonitoring.ai.service;

import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.CombinationSupply;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Queries PostgreSQL directly for daily available device counts grouped by relevant device-type
 * combinations, avoiding loading individual Device rows into JVM memory.
 */
@Repository
@RequiredArgsConstructor
public class DeviceCombinationAvailabilityQuery {
    private static final String SQL = """
            WITH days AS (
                SELECT
                    d::date AS slot_date,
                    ((d::date + CAST(:startTime AS time)) AT TIME ZONE :tz) AS slot_start,
                    ((d::date + CAST(:endTime AS time)) AT TIME ZONE :tz) AS slot_end
                FROM generate_series(CAST(:fromDate AS date), CAST(:toDate AS date), interval '1 day') AS d
            ),
            model_combos AS (
                SELECT
                    dmt.device_model_id,
                    string_agg(DISTINCT dt.code, ',' ORDER BY dt.code) AS type_combination
                FROM device_model_types dmt
                JOIN device_types dt ON dt.id = dmt.device_type_id
                WHERE dt.code IN (:requiredCodes)
                GROUP BY dmt.device_model_id
            )
            SELECT
                days.slot_date,
                mc.type_combination,
                COUNT(dev.id) AS available_count,
                string_agg(dev.id::text || chr(9) || dev.name, chr(10) ORDER BY dev.name) AS devices
            FROM days
            CROSS JOIN model_combos mc
            JOIN devices dev ON dev.model_id = mc.device_model_id
            WHERE dev.status NOT IN ('MAINTENANCE', 'OUT_OF_SERVICE', 'OFFLINE')
              AND NOT EXISTS (
                  SELECT 1
                  FROM resource_time_locks l
                  WHERE l.resource_id = dev.id
                    AND l.released_at IS NULL
                    AND l.mission_id <> :missionId
                    AND l.start_time < days.slot_end
                    AND l.end_time > days.slot_start
              )
            GROUP BY days.slot_date, mc.type_combination
            ORDER BY days.slot_date, mc.type_combination
            """;

    private final NamedParameterJdbcTemplate db;

    public Map<LocalDate, List<CombinationSupply>> findDailyCombinations(
            String missionId,
            Collection<String> requiredCodes,
            LocalDate fromDate,
            LocalDate toDate,
            LocalTime startTime,
            LocalTime endTime,
            ZoneId zone) {
        if (requiredCodes == null || requiredCodes.isEmpty()
                || fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            return Map.of();
        }

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("missionId", missionId)
                .addValue("requiredCodes", requiredCodes)
                .addValue("fromDate", fromDate)
                .addValue("toDate", toDate)
                .addValue("startTime", startTime)
                .addValue("endTime", endTime)
                .addValue("tz", zone.getId());

        Map<LocalDate, List<CombinationSupply>> byDate = new LinkedHashMap<>();
        db.query(SQL, params, rs -> {
            LocalDate slotDate = rs.getObject("slot_date", LocalDate.class);
            String combination = rs.getString("type_combination");
            int count = rs.getInt("available_count");
            String devices = rs.getString("devices");
            if (slotDate != null && combination != null && !combination.isBlank() && count > 0) {
                List<String> codes = Arrays.stream(combination.split(","))
                        .map(String::strip)
                        .filter(code -> !code.isEmpty())
                        .toList();
                if (!codes.isEmpty()) {
                    byDate.computeIfAbsent(slotDate, ignored -> new ArrayList<>())
                            .add(new CombinationSupply(
                                    codes, count, ResourceRefRows.parse(devices)));
                }
            }
        });
        return byDate;
    }
}
