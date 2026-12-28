package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.draft.ScopeRepository;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-surveys")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.assignment-enabled","odms.order-v2.review-enabled"},havingValue="true")
@RequiredArgsConstructor
public class SurveyAppointments {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService workflow;
    private final WorkflowFeatures features;
    private static final ZoneId LOCAL=ZoneId.of("Asia/Ho_Chi_Minh");
    public enum Op { PROPOSE, COUNTER, CONFIRM, OFFLINE, RESCHEDULE, WITHDRAW, DECLINE, CANCEL, NO_SHOW, DEPART, START, INACCESSIBLE, PARTIAL }
    public record Slot(@NotNull OffsetDateTime start,@NotNull OffsetDateTime end){}
    public record Input(@NotNull UUID operation,@NotNull UUID caseId,long workflowVersion,@NotNull Op action,
                        UUID appointment,Integer position,@Size(max=3) List<@NotNull @Valid Slot> slots,
                        OffsetDateTime expiresAt,@Size(max=150) String contact,@Size(max=300) String location,
                        @Size(max=500) String instructions,@Size(max=500) String evidence,
                        @Size(max=500) String reason,List<@NotNull UUID> completed){
        public Input(UUID operation,UUID caseId,long workflowVersion,Op action,UUID appointment,Integer position,
                     List<Slot> slots,OffsetDateTime expiresAt,String contact,String location,String instructions,String evidence){
            this(operation,caseId,workflowVersion,action,appointment,position,slots,expiresAt,contact,location,instructions,evidence,null,null);
        }
    }
    public record Confirmed(UUID id,OffsetDateTime start,OffsetDateTime end,OffsetDateTime departed,OffsetDateTime started,
                            String contact,String location,String instructions){}
    public record Calendar(UUID caseId,long workflowVersion,int travelMinutes,boolean manager,
                           Map<String,Object> appointment,List<Map<String,Object>> slots,List<Map<String,Object>> busy,
                           Confirmed booking,List<Map<String,Object>> history,List<Map<String,Object>> targets,boolean reviewExpired){}
    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void require(boolean ok){if(!ok)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void allow(boolean ok){if(!ok)throw new ApiException(ErrorCode.ACCESS_DENIED);}
    private static boolean filled(String text){return text!=null && !text.isBlank();}

    private Actor actor(){
        if(!features.allows(Action.REQUIRE_SURVEY)||!features.allows(Action.CLAIM)||!workflow.readable())
            throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var user=users.getCurrentUser();
        var a=new Actor(user.getId(),user.getRole().getCode());
        allow(!db.queryForList("""
            select u.id from users u join roles r on r.role_id=u.role_id where u.id=? and r.code=? and u.is_active and r.is_active
            """,a.id(),a.role().name()).isEmpty());
        return a;
    }

    @GetMapping("/policy")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<SurveyPlanning.Policy> policy(){
        allow(actor().role()==RoleCode.ADMIN);
        return ApiResponse.ok(SurveyPlanning.policy(db));
    }

    @PostMapping("/policy")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public ApiResponse<SurveyPlanning.Policy> configure(@RequestBody @Valid SurveyPlanning.Policy input){
        var admin=actor();
        allow(admin.role()==RoleCode.ADMIN);
        if(db.update("""
            insert into order_survey_policy(version,coverage,age_days,travel_minutes,waiver,actor_id)
            select version+1,?,?,?,?,? from order_survey_policy where version=? on conflict do nothing
            """,input.coverage(),input.ageDays(),input.travelMinutes(),input.waiver(),admin.id(),input.version())!=1)throw conflict();
        return ApiResponse.ok(SurveyPlanning.policy(db));
    }

    private State access(String id,Actor a){
        var s=workflow.load(id,true).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
        allow(a.role()==RoleCode.MANAGER && a.id().equals(s.manager()) ||
              a.role()==RoleCode.CUSTOMER && a.id().equals(s.customer()));
        if(s.stage()!=Stage.SURVEY)throw conflict();
        return s;
    }
    private UUID current(String order){
        var rows=db.queryForList("""
            select c.id from order_scope_heads h join order_survey_cases c on c.scope_id=h.current_id
            where h.order_id=?
              and exists(select from order_survey_targets t where t.case_id=c.id and t.decision in ('REQUIRED','RECOMMENDED'))
              and c.id=(select id from order_survey_cases where scope_id=h.current_id order by created_at desc limit 1)
            for share of h
            """,UUID.class,order);
        if(rows.isEmpty())throw conflict();
        return rows.getFirst();
    }
    private boolean reviewExpired(UUID caseId){
        return Boolean.TRUE.equals(db.queryForObject("""
            select valid_until<(clock_timestamp() at time zone 'Asia/Ho_Chi_Minh')::date
            from order_feasibility_reviews where id=?
            """,Boolean.class,caseId));
    }
    private Map<String,Object> latest(UUID id,Actor a,String manager){
        var rows=db.queryForList("""
            select id,status,contact,location,instructions,expires_at,proposer=? mine,change_reason,replaces_id,
              (expires_at<=clock_timestamp() or manager_id<>?) and status='OPEN' expired
            from order_survey_appointments where case_id=? and status in ('OPEN','CONFIRMED') and closed_at is null order by (status='OPEN') desc limit 1 for update
            """,a.id(),manager,id);
        return rows.isEmpty()?null:rows.getFirst();
    }
    @GetMapping("/{id}/calendar")
    @PreAuthorize("hasAnyRole('MANAGER','CUSTOMER')")
    @Transactional
    public ApiResponse<Calendar> calendar(@PathVariable String id){
        var a=actor();
        var s=access(id,a);
        var caseId=current(id);
        var appointment=latest(caseId,a,s.manager());
        boolean manager=a.role()==RoleCode.MANAGER;
        List<Map<String,Object>> slots=appointment==null?List.of():db.queryForList("""
            select position,starts_at,ends_at,chosen from order_survey_slots
            where appointment_id=? order by position
            """,appointment.get("id"));
        int buffer=SurveyPlanning.policy(db).travelMinutes();
        List<Map<String,Object>> busy=manager?db.queryForList("""
            select start_time starts_at,end_time ends_at,'HARD' kind from user_schedules
            where staff_id=? and status<>'CANCELLED' and end_time>now()-make_interval(mins=>?)
            union all
            select starts_at,ends_at,'SOFT' from order_survey_slots t join order_survey_appointments a on a.id=t.appointment_id
            join order_feasibility_reviews f on f.id=a.case_id join order_workflows w on w.order_id=f.order_id
            where a.manager_id=? and a.manager_id=w.manager_id and a.status='OPEN' and a.expires_at>now() and w.stage='SURVEY'
            order by 1 limit 100
            """,a.id(),buffer,a.id()):List.of();
        var b=SurveyVisits.booking(db,caseId);
        var booked=b==null?null:new Confirmed(b.id(),b.start(),b.end(),b.departed(),b.started(),b.contact(),b.location(),b.instructions());
        return ApiResponse.ok(new Calendar(caseId,s.workflowVersion(),buffer,manager,appointment,slots,busy,
                booked,SurveyVisits.history(db,caseId),SurveyVisits.targets(db,caseId),reviewExpired(caseId)));
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString="${odms.order-v2.survey-expiry-ms:60000}")
    @Transactional
    public void expireOffers(){
        if(!features.allows(Action.REQUIRE_SURVEY) || !features.allows(Action.CLAIM) || !workflow.readable())return;
        db.update("""
            update order_survey_appointments set status='REPLACED',closed_at=clock_timestamp(),outcome='EXPIRED'
            where id in (select id from order_survey_appointments where status='OPEN' and expires_at<=clock_timestamp()
                         order by expires_at limit 100 for update skip locked)
            """);
    }

    @PostMapping("/{id}/calendar")
    @PreAuthorize("hasAnyRole('MANAGER','CUSTOMER')")
    @Transactional
    public ApiResponse<Boolean> change(@PathVariable String id,@Valid @RequestBody Input in){
        var a=actor();
        var s=access(id,a);
        String hash=ScopeRepository.digest(in);
        var prior=db.queryForList("select fingerprint from order_intake_commands where order_id=? and actor_id=? and operation_id=?",
                String.class,id,a.id(),in.operation);
        if(!prior.isEmpty()){
            if(!prior.getFirst().equals(hash))throw conflict();
            return ApiResponse.ok(true);
        }
        if(s.workflowVersion()!=in.workflowVersion || !current(id).equals(in.caseId))throw conflict();
        if(reviewExpired(in.caseId) && !Set.of(Op.CANCEL,Op.WITHDRAW,Op.DECLINE,Op.NO_SHOW,Op.INACCESSIBLE,Op.PARTIAL).contains(in.action))
            throw conflict();
        // All reservations for the same manager serialize, including bookings on different orders.
        allow(!db.queryForList("""
            select u.id from users u join roles r on r.role_id=u.role_id where u.id=? and u.is_active and r.is_active
            and r.code='MANAGER' for no key update of u
            """,s.manager()).isEmpty());
        var old=latest(in.caseId,a,s.manager());
        boolean manager=a.role()==RoleCode.MANAGER;
        var booking=SurveyVisits.booking(db,in.caseId);
        var offer=old!=null && "OPEN".equals(old.get("status"))?old:null;
        UUID appointment;
        if(Set.of(Op.PROPOSE,Op.RESCHEDULE,Op.OFFLINE,Op.CONFIRM,Op.COUNTER).contains(in.action)){
            if(!Objects.equals(in.appointment,old==null?null:old.get("id")))throw conflict();
            appointment=proposeOrConfirm(in,s,a,manager,offer,booking);
        }else{
            SurveyVisits.handle(db,in,offer,booking,a.id(),manager,OffsetDateTime.now(LOCAL));
            appointment=in.appointment;
        }
        db.update("insert into order_intake_commands(order_id,actor_id,operation_id,fingerprint) values(?,?,?,?)",id,a.id(),in.operation,hash);
        db.update("update orders set version=version+1,updated_at=now() where id=?",id);
        db.update("update order_workflows set workflow_version=workflow_version+1 where order_id=?",id);
        WorkflowHistory.recordEvent(db,s,workflow.load(id,false).orElseThrow(),a,in.operation,WorkflowCorrelationFilter.current(),
                "APPOINTMENT_"+in.action,true,appointment,in.reason==null?in.evidence:in.reason,true);
        return ApiResponse.ok(true);
    }

    private UUID proposeOrConfirm(Input in,State s,Actor a,boolean manager,Map<String,Object> old,SurveyVisits.Booking booking){
        require(in.completed==null);
        boolean expired=old!=null && Boolean.TRUE.equals(old.get("expired"));
        boolean confirm=in.action==Op.CONFIRM;
        boolean offline=in.action==Op.OFFLINE;
        var now=OffsetDateTime.now(LOCAL);
        int buffer=SurveyPlanning.policy(db).travelMinutes();
        boolean reschedule=in.action==Op.RESCHEDULE;
        if(booking!=null){
            require(booking.departed()==null && booking.started()==null && booking.start().isAfter(now));
            if(reschedule)require((old==null || expired) && filled(in.reason));
            else require((confirm || in.action==Op.COUNTER) && old!=null && booking.id().equals(old.get("replaces_id")));
        }else require(!reschedule && (old==null || old.get("replaces_id")==null));
        String ignore=booking==null?null:booking.schedule();
        UUID appointment=in.operation;
        Slot choice=null;
        int position=1;
        if(confirm){
            allow(old!=null && !expired && Boolean.FALSE.equals(old.get("mine")));
            require(in.position!=null && in.slots==null && in.evidence==null);
            position=in.position;
            appointment=in.appointment;
            var slots=db.query("""
                select starts_at,ends_at from order_survey_slots where appointment_id=? and position=?
                """,(r,i)->new Slot(r.getObject(1,OffsetDateTime.class),r.getObject(2,OffsetDateTime.class)),appointment,position);
            require(slots.size()==1);
            choice=slots.getFirst();
            checkSlot(s.manager(),choice,buffer,now,ignore);
            if(booking!=null)SurveyVisits.finish(db,booking,a.id(),"REPLACED",(String)old.get("change_reason"),now);
        }else{
            if(in.action==Op.COUNTER)allow(old!=null && !expired && Boolean.FALSE.equals(old.get("mine")));
            else if(!reschedule)allow(manager && (offline || old==null || expired));
            require(in.slots!=null && !in.slots.isEmpty() && in.slots.size()<=3 && filled(in.contact) && filled(in.location));
            if(offline)require(in.slots.size()==1 && filled(in.evidence));
            else require(in.expiresAt!=null && in.expiresAt.isAfter(now) && in.evidence==null);
            var expiry=offline?in.slots.getFirst().start:in.expiresAt;
            OffsetDateTime last=null;
            for(var slot:in.slots){
                checkSlot(s.manager(),slot,buffer,now,ignore);
                if(booking!=null)require(!expiry.isAfter(booking.start()));
                require(!expiry.isAfter(slot.start) && (last==null || !slot.start.isBefore(last)));
                last=slot.end;
            }
            if(old!=null)SurveyVisits.closeOffer(db,in.appointment,a.id(),expired?"EXPIRED":"REPLACED",in.reason);
            UUID previous=in.appointment;
            if(previous==null){
                var prior=db.queryForList("select id from order_survey_appointments where case_id=? and closed_at is not null order by closed_at desc limit 1",UUID.class,in.caseId);
                if(!prior.isEmpty())previous=prior.getFirst();
            }
            db.update("""
                insert into order_survey_appointments(id,case_id,previous_id,manager_id,proposer,expires_at,contact,location,instructions,status,replaces_id,change_reason)
                values(?,?,?,?,?,?,?,?,?,'OPEN',?,?)
                """,appointment,in.caseId,previous,s.manager(),a.id(),expiry,in.contact,in.location,
                    Objects.toString(in.instructions,""),booking==null?null:booking.id(),
                    booking!=null && !reschedule?(String)old.get("change_reason"):in.reason);
            int index=0;
            for(var slot:in.slots)db.update("""
                insert into order_survey_slots(appointment_id,position,starts_at,ends_at) values(?,?,?,?)
                """,appointment,++index,slot.start,slot.end);
            if(offline)choice=in.slots.getFirst();
        }
        if(choice!=null){
            String schedule=UUID.randomUUID().toString();
            db.update("""
                insert into user_schedules(id,version,created_at,staff_id,start_time,end_time,schedule_type,reference_id,status,notes)
                values(?,0,now(),?,?,?,'OTHER',?,'SCHEDULED','Order site survey')
                """,schedule,s.manager(),choice.start,choice.end,appointment.toString());
            db.update("update order_survey_slots set chosen=true where appointment_id=? and position=?",appointment,position);
            if(db.update("""
                update order_survey_appointments set status='CONFIRMED',confirmed_by=?,confirmed_at=clock_timestamp(),evidence=?,schedule_id=?
                where id=? and expires_at>clock_timestamp()
                """,a.id(),in.evidence,schedule,appointment)!=1)throw conflict();
        }
        return appointment;
    }

    private void checkSlot(String manager,Slot slot,int buffer,OffsetDateTime now,String ignore){
        require(slot.start.isAfter(now) && slot.end.isAfter(slot.start));
        if(!db.queryForList("""
            select id from user_schedules where staff_id=? and status<>'CANCELLED' and start_time<? and end_time>? and id is distinct from ? limit 1
            """,manager,slot.end.plusMinutes(buffer),slot.start.minusMinutes(buffer),ignore).isEmpty())throw conflict();
    }
}
