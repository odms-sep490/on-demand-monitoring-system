package com.ondemandmonitoring.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class DailyStaffAvailabilityQueryTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final NamedParameterJdbcTemplate db = mock(NamedParameterJdbcTemplate.class);
    private final DailyStaffAvailabilityQuery query = new DailyStaffAvailabilityQuery(db);

    @Test
    void returnsEmptyMapWhenDateRangeIsInvalid() {
        Map<LocalDate, Integer> result = query.findDailyAvailableStaffCounts(
                "mission-1",
                LocalDate.of(2026, 12, 15),
                LocalDate.of(2026, 12, 11),
                LocalTime.of(8, 0),
                LocalTime.of(11, 0),
                ZONE);

        assertThat(result).isEmpty();
        verifyNoInteractions(db);
    }

    @Test
    void bindsScheduleParametersAndMapsDailyAvailableCounts() {
        LocalDate day1 = LocalDate.of(2026, 12, 11);
        LocalDate day2 = LocalDate.of(2026, 12, 12);

        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(2);
            ResultSet rs1 = mock(ResultSet.class);
            when(rs1.getObject("slot_date", LocalDate.class)).thenReturn(day1);
            when(rs1.getInt("available_count")).thenReturn(7);
            handler.processRow(rs1);

            ResultSet rs2 = mock(ResultSet.class);
            when(rs2.getObject("slot_date", LocalDate.class)).thenReturn(day2);
            when(rs2.getInt("available_count")).thenReturn(0);
            handler.processRow(rs2);
            return null;
        }).when(db).query(eq(DailyStaffAvailabilityQuery.SQL), any(MapSqlParameterSource.class), any(RowCallbackHandler.class));

        Map<LocalDate, Integer> result = query.findDailyAvailableStaffCounts(
                "mission-1",
                day1,
                day2,
                LocalTime.of(8, 0),
                LocalTime.of(11, 0),
                ZONE);

        assertThat(result).containsExactly(Map.entry(day1, 7), Map.entry(day2, 0));

        ArgumentCaptor<MapSqlParameterSource> paramsCaptor = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(db).query(eq(DailyStaffAvailabilityQuery.SQL), paramsCaptor.capture(), any(RowCallbackHandler.class));
        MapSqlParameterSource params = paramsCaptor.getValue();
        assertThat(params.getValue("missionId")).isEqualTo("mission-1");
        assertThat(params.getValue("fromDate")).isEqualTo(day1);
        assertThat(params.getValue("toDate")).isEqualTo(day2);
        assertThat(params.getValue("startTime")).isEqualTo(LocalTime.of(8, 0));
        assertThat(params.getValue("endTime")).isEqualTo(LocalTime.of(11, 0));
        assertThat(params.getValue("tz")).isEqualTo("Asia/Ho_Chi_Minh");

        assertThat(DailyStaffAvailabilityQuery.SQL)
                .contains("u.office_maintenance = FALSE")
                .contains("resource_time_locks")
                .contains("user_schedules")
                .contains("IS DISTINCT FROM :missionId")
                .contains("('SHIFT', 'ON_CALL')");
    }
}
