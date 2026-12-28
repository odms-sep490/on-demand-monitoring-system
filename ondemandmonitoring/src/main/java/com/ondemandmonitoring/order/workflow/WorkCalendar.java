package com.ondemandmonitoring.order.workflow;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;
import com.ondemandmonitoring.order.workflow.OrderWorkflow.Stage;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;

/** ISO weekday numbers. The closing instant belongs to the preceding shift as a deadline only. */
public record WorkCalendar(long revision, boolean enabled, SortedSet<Integer> weekdays,
                           int opens, int closes, SortedSet<LocalDate> holidays, Map<Stage,Integer> stageMinutes) {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<Stage> INTERNAL=EnumSet.of(Stage.SUBMITTED,Stage.INITIAL_REVIEW,Stage.FEASIBILITY_REVIEW,
        Stage.SURVEY,Stage.SCOPE_PREPARATION,Stage.SCOPE_CONFIRMATION);

    public WorkCalendar(long revision,boolean enabled,SortedSet<Integer> weekdays,int opens,int closes,SortedSet<LocalDate> holidays){
        this(revision,enabled,weekdays,opens,closes,holidays,Map.of());
    }

    public WorkCalendar {
        if (revision < 0 || weekdays == null || weekdays.isEmpty() || weekdays.first() < 1 ||
            weekdays.last() > 7 || opens < 0 || opens > 1380 || closes < 60 || closes > 1440 || closes - opens < 60 ||
            holidays == null || holidays.size() > 366) throw new ApiException(ErrorCode.INVALID_REQUEST);
        weekdays = Collections.unmodifiableSortedSet(new TreeSet<>(weekdays));
        holidays = Collections.unmodifiableSortedSet(new TreeSet<>(holidays));
        if(stageMinutes==null)stageMinutes=Map.of();
        for(var entry:stageMinutes.entrySet()){
            Integer value=entry.getValue();
            if(!INTERNAL.contains(entry.getKey())||value==null||value<1||value>14400)
                throw new ApiException(ErrorCode.INVALID_REQUEST);
        }
        stageMinutes=Map.copyOf(stageMinutes);
    }

    static WorkCalendar read(JdbcTemplate db,Long revision){
        return db.query("""
            select revision,enabled,weekdays,opens,closes,holidays,stage_minutes from order_work_calendars
            where (?::bigint is null or revision=?) order by revision desc limit 1
            """,(r,i)->new WorkCalendar(r.getLong(1),r.getBoolean(2),
                new TreeSet<>(Arrays.asList(JSON.readValue(r.getString(3),Integer[].class))),r.getInt(4),r.getInt(5),
                new TreeSet<>(Arrays.asList(JSON.readValue(r.getString(6),LocalDate[].class))),
                JSON.readValue(r.getString(7),new TypeReference<Map<Stage,Integer>>(){})),revision,revision)
            .stream().findFirst().orElseGet(WorkCalendar::initial);
    }

    record Schedule(long revision,int minutes,Instant start,Instant due){
        void save(JdbcTemplate db,String order,long version,Stage stage){
            db.update("""
                insert into order_stage_clocks(order_id,workflow_version,stage,calendar_revision,minutes,started_at,due_at)
                values(?,?,?,?,?,?,?)
                """,order,version,stage.name(),revision,minutes,java.sql.Timestamp.from(start),java.sql.Timestamp.from(due));
        }
    }

    static Schedule schedule(JdbcTemplate db,Stage stage,Instant explicit){
        if(explicit!=null||!INTERNAL.contains(stage))return null;
        var policy=read(db,null);
        Integer minutes=policy.stageMinutes.get(stage);
        if(!policy.enabled||minutes==null)return null;
        var start=db.queryForObject("select clock_timestamp()",java.sql.Timestamp.class).toInstant();
        var due=policy.add(start,minutes*60L);
        return new Schedule(policy.revision,minutes,start,due);
    }

    static WorkCalendar initial() {
        return new WorkCalendar(0,false,new TreeSet<>(List.of(1,2,3,4,5)),480,1020,new TreeSet<>());
    }

    private boolean works(LocalDate day) {
        return weekdays.contains(day.getDayOfWeek().getValue()) && !holidays.contains(day);
    }

    long seconds(Instant from, Instant until) {
        if (until.isBefore(from)) return -seconds(until, from);
        LocalDate first=from.atZone(ZONE).toLocalDate(), last=until.atZone(ZONE).toLocalDate();
        long total=0;
        for (var day=first; !day.isAfter(last); day=day.plusDays(1)) {
            if (!works(day)) continue;
            var midnight=day.atStartOfDay(ZONE);
            var start=midnight.plusMinutes(opens).toInstant();
            var end=midnight.plusMinutes(closes).toInstant();
            total+=Math.max(0,Duration.between(start.isBefore(from)?from:start,end.isAfter(until)?until:end).getSeconds());
        }
        return total;
    }

    Instant add(Instant from,long remaining) {
        if (remaining<=0) return from;
        for (var day=from.atZone(ZONE).toLocalDate(); ;day=day.plusDays(1)) {
            if (!works(day)) continue;
            var midnight=day.atStartOfDay(ZONE);
            var start=midnight.plusMinutes(opens).toInstant();
            if (start.isBefore(from)) start=from;
            var end=midnight.plusMinutes(closes).toInstant();
            long available=Duration.between(start,end).getSeconds();
            if (available<=0) continue;
            if (remaining<=available) return start.plusSeconds(remaining);
            remaining-=available;
        }
    }
}
