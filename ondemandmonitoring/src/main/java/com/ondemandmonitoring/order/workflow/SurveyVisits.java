package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.ondemandmonitoring.order.workflow.SurveyAppointments.*;

final class SurveyVisits {
    private SurveyVisits(){}
    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void require(boolean valid){if(!valid)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void allow(boolean valid){if(!valid)throw new ApiException(ErrorCode.ACCESS_DENIED);}

    record Booking(UUID id,String owner,String schedule,OffsetDateTime start,OffsetDateTime end,
                   OffsetDateTime departed,OffsetDateTime started,String contact,String location,String instructions){}
    static Booking booking(JdbcTemplate db,UUID key){
        var rows=db.query("""
            select a.id,a.manager_id,a.schedule_id,t.starts_at,t.ends_at,a.departed_at,a.started_at,a.contact,a.location,a.instructions
            from order_survey_appointments a join order_survey_slots t on t.appointment_id=a.id and t.chosen
            where a.case_id=? and a.status='CONFIRMED' and a.closed_at is null for update of a
            """,(r,i)->new Booking(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getObject(4,OffsetDateTime.class),
                    r.getObject(5,OffsetDateTime.class),r.getObject(6,OffsetDateTime.class),r.getObject(7,OffsetDateTime.class),
                    r.getString(8),r.getString(9),r.getString(10)),key);
        return rows.isEmpty()?null:rows.getFirst();
    }

    static List<Map<String,Object>> history(JdbcTemplate db,UUID key){
        return db.queryForList("""
            select a.id,a.outcome,a.departed_at,a.started_at,a.closed_at,a.close_reason,a.change_reason,
                   t.starts_at,t.ends_at,a.location,a.previous_id,a.replaces_id
              from order_survey_appointments a left join order_survey_slots t on t.appointment_id=a.id and t.chosen
             where a.case_id=? and a.closed_at is not null order by a.closed_at desc limit 30
            """,key);
    }
    static List<Map<String,Object>> targets(JdbcTemplate db,UUID key){
        return db.queryForList("""
            select t.object_id,t.application_id,p.appointment_id completed_on,v.item->>'name' label,
                   r.service_snapshot->'applications'->(t.application_id::text)->'service'->>'nameVi' name_vi,
                   r.service_snapshot->'applications'->(t.application_id::text)->'service'->>'nameEn' name_en
              from order_survey_targets t join order_scope_revisions r on r.id=t.scope_id
              join order_monitoring_object_versions v on v.revision_id=t.scope_id and v.object_id=t.object_id
              left join order_survey_progress p using(case_id,application_id)
             where t.case_id=? and t.decision in ('REQUIRED','RECOMMENDED') order by v.sort_index,t.application_id
            """,key);
    }

    static void closeOffer(JdbcTemplate db,UUID id,String actor,String outcome,String reason){
        if(db.update("""
            update order_survey_appointments set status='REPLACED',outcome=?,closed_by=?,closed_at=clock_timestamp(),close_reason=?
            where id=? and status='OPEN'
            """,outcome,actor,reason,id)!=1)throw conflict();
    }

    static void finish(JdbcTemplate db,Booking b,String actor,String outcome,String reason,OffsetDateTime now){
        // Never touch STAFF or Mission reservations or a row changed outside this booking.
        boolean elapsed=now.isAfter(b.start);
        if(db.update("""
            update user_schedules set status=?,end_time=case when ? then least(end_time,?) else end_time end,
              updated_at=clock_timestamp(),version=version+1
            where id=? and staff_id=? and schedule_type='OTHER' and reference_id=? and status='SCHEDULED'
              and start_time=? and end_time=?
            """,elapsed?"COMPLETED":"CANCELLED",elapsed,now,b.schedule,b.owner,b.id.toString(),b.start,b.end)!=1)throw conflict();
        if(db.update("""
            update order_survey_appointments set outcome=?,closed_by=?,closed_at=clock_timestamp(),close_reason=?
            where id=? and status='CONFIRMED' and closed_at is null
            """,outcome,actor,reason,b.id)!=1)throw conflict();
    }

    static void handle(JdbcTemplate db,Input in,Map<String,Object> offer,Booking b,String actor,boolean manager,OffsetDateTime now){
        boolean milestone=in.action()==Op.DEPART || in.action()==Op.START;
        if(!milestone)require(in.reason()!=null && !in.reason().isBlank());
        require(in.slots()==null && in.position()==null && in.evidence()==null &&
            (in.action()==Op.PARTIAL || in.completed()==null));
        if(in.action()==Op.WITHDRAW || in.action()==Op.DECLINE){
            if(offer==null || !offer.get("id").equals(in.appointment()) || Boolean.TRUE.equals(offer.get("expired")))throw conflict();
            allow(Boolean.TRUE.equals(offer.get("mine"))==(in.action()==Op.WITHDRAW));
            closeOffer(db,in.appointment(),actor,in.action().name(),in.reason());
            return;
        }
        if(b==null || !b.id.equals(in.appointment()))throw conflict();
        if(in.action()!=Op.CANCEL && in.action()!=Op.NO_SHOW)allow(manager);
        switch(in.action()){
            case CANCEL -> require(b.started==null && (now.isBefore(b.start) || b.departed!=null && now.isBefore(b.end)));
            case NO_SHOW -> require(b.started==null && !now.isBefore(b.start));
            case INACCESSIBLE -> require(b.departed!=null || !now.isBefore(b.start));
            case DEPART -> {
                require(b.started==null && b.departed==null && now.isBefore(b.end));
                db.update("update order_survey_appointments set departed_at=clock_timestamp() where id=?",b.id);
            }
            case START -> {
                require(b.started==null && !now.isBefore(b.start) && now.isBefore(b.end));
                db.update("update order_survey_appointments set started_at=clock_timestamp() where id=?",b.id);
            }
            case PARTIAL -> {
                require(b.started!=null && in.completed()!=null && !in.completed().isEmpty());
                var remaining=db.queryForList("""
                    select application_id from order_survey_targets where case_id=? and decision in ('REQUIRED','RECOMMENDED')
                    except select application_id from order_survey_progress where case_id=?
                    """,UUID.class,in.caseId(),in.caseId());
                require(remaining.size()>in.completed().size() && remaining.containsAll(in.completed())
                    && new HashSet<>(in.completed()).size()==in.completed().size());
                for(var target:in.completed())db.update("""
                    insert into order_survey_progress(case_id,appointment_id,application_id) values(?,?,?)
                    """,in.caseId(),b.id,target);
            }
            default -> throw conflict();
        }
        if(offer!=null)closeOffer(db,(UUID)offer.get("id"),actor,"REPLACED",in.reason());
        if(!milestone)finish(db,b,actor,in.action().name(),in.reason(),now);
    }
}
