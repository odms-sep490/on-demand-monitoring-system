package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.ApiException;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkCalendarTest {
    private final WorkCalendar policy=new WorkCalendar(1,true,WorkCalendar.initial().weekdays(),480,1020,
        new TreeSet<>(List.of(LocalDate.parse("2026-12-21"))));
    private final Instant friday=Instant.parse("2026-12-18T09:30:00Z");
    private final Instant tuesday=Instant.parse("2026-12-22T01:30:00Z");

    @Test void skipsWeekendAndMondayHolidayInVietnam(){
        assertEquals(tuesday,policy.add(friday,3600));
        assertEquals(3600,policy.seconds(friday,tuesday));
        assertEquals(-3600,policy.seconds(tuesday,friday));
    }
    @Test void exactCloseAndResumption(){
        var close=friday.plusSeconds(1800);
        assertEquals(close,policy.add(friday,1800));
        assertEquals(tuesday,policy.add(close,1800));
        assertEquals(close,policy.add(close,0));
        assertEquals(0,policy.seconds(close,tuesday.minusSeconds(1800)));
    }
    @Test void excludesInvalidOrEmptyWorkWindows(){
        assertThrows(ApiException.class,()->new WorkCalendar(1,true,new TreeSet<>(),480,1020,new TreeSet<>()));
        assertThrows(ApiException.class,()->new WorkCalendar(1,true,policy.weekdays(),480,479,new TreeSet<>()));
    }
    @Test void onlyInternalStagesMayReceiveAutomaticClocks(){
        for(var stage:List.of(OrderWorkflow.Stage.WAITING_CUSTOMER_RESPONSE,OrderWorkflow.Stage.READY_FOR_QUOTATION,
            OrderWorkflow.Stage.FINISHED)){
            assertThrows(ApiException.class,()->new WorkCalendar(1,true,policy.weekdays(),480,1020,policy.holidays(),Map.of(stage,60)));
        }
        for(int value:List.of(0,-1,14401))
            assertThrows(ApiException.class,()->new WorkCalendar(1,true,policy.weekdays(),480,1020,policy.holidays(),
                Map.of(OrderWorkflow.Stage.SUBMITTED,value)));
        assertTrue(WorkCalendar.initial().stageMinutes().isEmpty());
        assertNull(WorkCalendar.schedule(null,OrderWorkflow.Stage.SUBMITTED,friday));
        assertNull(WorkCalendar.schedule(null,OrderWorkflow.Stage.WAITING_CUSTOMER_RESPONSE,null));
    }

    @Test void calendarRoundTrip(){
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        assertEquals(policy,mapper.readValue(mapper.writeValueAsString(policy),WorkCalendar.class));
        var scheduled=new WorkCalendar(1,true,policy.weekdays(),480,1020,policy.holidays(),
            Map.of(OrderWorkflow.Stage.SUBMITTED,60));
        assertEquals(scheduled,mapper.readValue(mapper.writeValueAsString(scheduled),WorkCalendar.class));
    }
}
