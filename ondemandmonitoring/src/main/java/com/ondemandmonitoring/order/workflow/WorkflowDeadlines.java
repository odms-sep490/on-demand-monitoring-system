package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/order-deadlines")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.deadline-enabled"},havingValue="true")
@RequiredArgsConstructor
public class WorkflowDeadlines {
    private final JdbcTemplate db;
    private final OrderWorkflowService flow;
    private final AuthenticatedUserResolver users;
    private final WorkflowFeatures flags;
    public enum Op {REQUEST,EXTEND,DECLINE,HOLD,RESUME}
    public record Input(long workflow,long revision,@NotNull Op action,Instant date,@NotBlank @Size(max=500) String reason,
                        Long calendarRevision,Integer minutes){
        public Input(long workflow,long revision,Op action,Instant date,String reason){
            this(workflow,revision,action,date,reason,null,null);
        }
    }
    public record Clock(long workflow,long revision,String responsible,Instant due,Instant review,boolean pending,
                        String milestone,String reason,long seconds,boolean customer,Long calendarRevision,
                        WorkCalendar availableCalendar,boolean overdue,Integer scheduledMinutes,String stage){}
    private static final tools.jackson.databind.json.JsonMapper JSON=tools.jackson.databind.json.JsonMapper.builder().build();

    private WorkCalendar calendar(Long revision){
        return WorkCalendar.read(db,revision);
    }
    @GetMapping("/settings/calendar")
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<WorkCalendar> settings(){
        permit(actor().role()==RoleCode.ADMIN);
        return ApiResponse.ok(calendar(null));
    }
    @PostMapping("/settings/calendar")
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<WorkCalendar> configure(@RequestBody WorkCalendar value){
        var a=actor();
        permit(a.role()==RoleCode.ADMIN);
        if(calendar(null).revision()!=value.revision())throw conflict();
        if(db.update("""
            insert into order_work_calendars(revision,actor_id,enabled,weekdays,opens,closes,holidays,stage_minutes)
            values(?,?,?,?::jsonb,?,?,?::jsonb,?::jsonb) on conflict do nothing
            """,value.revision()+1,a.id(),value.enabled(),JSON.writeValueAsString(value.weekdays()),value.opens(),
            value.closes(),JSON.writeValueAsString(value.holidays()),JSON.writeValueAsString(value.stageMinutes()))!=1)throw conflict();
        return ApiResponse.ok(calendar(value.revision()+1));
    }
    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void check(boolean valid){if(!valid)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    private static void permit(boolean valid){if(!valid)throw new ApiException(ErrorCode.ACCESS_DENIED);}
    private OrderWorkflow.Actor actor(){
        permit(flow.readable());
        var u=users.getCurrentUser();
        var actor=new OrderWorkflow.Actor(u.getId(),u.getRole().getCode());
        permit(!db.queryForList("select u.id from users u join roles r on r.role_id=u.role_id where u.id=? and r.code=? and r.is_active and u.is_active for share of u,r",actor.id(),actor.role().name()).isEmpty());
        return actor;
    }
    private Clock read(String id,OrderWorkflow.Actor a){
        var s=flow.load(id,true).orElseThrow(WorkflowDeadlines::conflict);
        boolean customer=a.role()==RoleCode.CUSTOMER;
        permit(customer?s.customer().equals(a.id()):a.role()==RoleCode.ADMIN||a.role()==RoleCode.MANAGER&&a.id().equals(s.manager()));
        return db.query("""
            select d.workflow_version,d.revision,case when d.pending or d.review_at is not null
              then case when d.manager_id is null then 'ADMIN' else 'MANAGER' end else d.responsible end,
              d.due_at,d.review_at,d.pending,d.milestone,d.reason,d.remaining_seconds,
              case when e.revision is null then c.calendar_revision else e.calendar_revision end,c.minutes,d.stage
            from odms_deadline_candidates d join order_workflows w using(order_id,workflow_version)
            left join order_stage_clocks c on c.order_id=w.order_id and c.workflow_version=w.stage_clock_version
            left join order_deadline_events e on e.order_id=w.order_id and e.revision=d.revision
              and e.workflow_version=coalesce(w.stage_clock_version,w.workflow_version)
            where d.order_id=?
            """,(r,i)->{
                var due=r.getTimestamp(4)==null?null:r.getTimestamp(4).toInstant();
                var review=r.getTimestamp(5)==null?null:r.getTimestamp(5).toInstant();
                var pinned=r.getObject(10,Long.class);
                var policy=calendar(pinned);
                var now=Instant.now();
                long seconds=review!=null?r.getLong(9):due==null?0:pinned==null?
                    Duration.between(now,due).getSeconds():policy.seconds(now,due);
                return new Clock(r.getLong(1),r.getLong(2),r.getString(3),due,review,r.getBoolean(6),r.getString(7),
                    r.getString(8),seconds,customer,pinned,customer||!policy.enabled()?null:policy,
                    review==null&&due!=null&&!due.isAfter(now),r.getObject(11,Integer.class),r.getString(12));
            },id)
            .stream().findFirst().orElseThrow(WorkflowDeadlines::conflict);
    }
    @GetMapping("/{id}")
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','CUSTOMER','ADMIN')")
    public ApiResponse<Clock> get(@PathVariable String id){return ApiResponse.ok(read(id,actor()));}

    @GetMapping
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
    public ApiResponse<List<Map<String,Object>>> alerts(@RequestParam(required=false) String milestone,
                                                      @RequestParam(defaultValue="0") int page){
        var a=actor();
        permit(a.role()==RoleCode.ADMIN||a.role()==RoleCode.MANAGER);
        check(page>=0&&page<=10000&&(milestone==null||milestone.length()<=40));
        return ApiResponse.ok(db.queryForList("""
            select order_id,order_code,responsible,milestone,due_at,review_at,internal
            from odms_review_alerts where (? or (not internal and manager_id=?))
              and (?::text is null or milestone=?)
            order by internal desc,coalesce(review_at,due_at) nulls first,order_id,milestone limit 100 offset ?
            """,a.role()==RoleCode.ADMIN,a.id(),milestone,milestone,page*100));
    }
    @PostMapping("/{id}")
    @Transactional
    @PreAuthorize("hasAnyRole('MANAGER','CUSTOMER','ADMIN')")
    public ApiResponse<Clock> apply(@PathVariable String id,@Valid @RequestBody Input in){
        var a=actor();
        var old=read(id,a);
        if(old.workflow!=in.workflow||old.revision!=in.revision)throw conflict();
        permit(!old.customer||in.action==Op.REQUEST&&old.responsible.equals("CUSTOMER"));
        var now=Instant.now();
        var due=old.due;
        Long pinned=old.calendarRevision;
        check(in.action==Op.EXTEND||(in.minutes==null&&in.calendarRevision==null));
        Instant review=null;
        boolean pending=false;
        switch(in.action){
            case REQUEST->{check(!old.pending&&old.review==null&&due!=null);pending=true;}
            case DECLINE->check(old.pending&&old.review==null);
            case EXTEND->{
                check(old.review==null);
                if(in.minutes==null){
                    check(in.calendarRevision==null&&in.date!=null&&in.date.isAfter(now)&&(due==null||in.date.isAfter(due)));
                    due=in.date;
                    pinned=null;
                }else{
                    check(in.date==null&&in.minutes>0&&in.minutes<=14400);
                    var policy=old.availableCalendar;
                    if(policy==null||!Objects.equals(in.calendarRevision,policy.revision()))throw conflict();
                    pinned=policy.revision();
                    due=policy.add(due!=null&&due.isAfter(now)?due:now,in.minutes*60L);
                }
            }
            case HOLD->{
                check(!old.pending&&due!=null&&old.review==null&&in.date!=null&&in.date.isAfter(now));
                review=in.date;
            }
            case RESUME->{
                check(old.review!=null);
                due=pinned==null?now.plusSeconds(Math.max(0,old.seconds)):old.availableCalendar.add(now,old.seconds);
            }
        }
        db.update("""
            insert into order_deadline_events(order_id,workflow_version,revision,actor_id,action,due_at,
              remaining_seconds,review_at,pending,reason,calendar_revision,extension_minutes)
            select order_id,coalesce(stage_clock_version,workflow_version),?,?,?,?,?,?,?,?,?,?
            from order_workflows where order_id=?
            """,old.revision+1,a.id(),in.action.name(),Timestamp.from(due),Math.max(0,old.seconds),
            review==null?null:Timestamp.from(review),pending,in.reason,pinned,in.minutes,id);
        db.update("""
            update order_workflow_outbox q set state='CANCELLED' from order_workflow_events e
            where q.event_id=e.id and e.order_id=? and q.state='PENDING' and q.milestone like 'SLA:%'
            """,id);
        return ApiResponse.ok(read(id,a));
    }
    @Scheduled(fixedDelayString="${odms.order-v2.deadline-delay-ms:300000}")
    @Transactional
    public void remind(){
        if(!flags.deadlineJob||!flow.readable())return;
        db.update("""
            with batch as (
              select d.* from odms_overdue_stages d join order_workflows w using(order_id,workflow_version)
              where not exists(select from order_stage_escalations a where
                (a.order_id,a.clock_version,a.revision)=(d.order_id,d.clock_version,d.revision))
              order by d.due_at,d.order_id limit 50 for update of w skip locked
            )
            insert into order_stage_escalations(order_id,clock_version,revision,due_at)
            select order_id,clock_version,revision,due_at from batch on conflict do nothing
            """);
        db.update("""
            with batch as (
              select d.*,e.id event_id,e.visibility,coalesce(w.stage_clock_version,d.workflow_version) obligation
              from odms_deadline_candidates d
              join order_workflows w on w.order_id=d.order_id and w.workflow_version=d.workflow_version
              join order_workflow_events e on e.order_id=d.order_id and e.sequence_no=d.workflow_version+1
              where d.milestone is not null and not exists(select from order_deadline_alerts a where
                (a.order_id,a.workflow_version,a.revision,a.milestone)=(d.order_id,coalesce(w.stage_clock_version,d.workflow_version),d.revision,d.milestone))
              order by d.due_at,d.order_id limit 50 for update of w skip locked
            ), claimed as (
              insert into order_deadline_alerts(order_id,workflow_version,revision,milestone)
              select order_id,obligation,revision,milestone from batch on conflict do nothing
              returning order_id,workflow_version as obligation,revision,milestone
            ), notices as (
              select b.*,b.responsible='CUSTOMER' and b.milestone in ('OVERDUE','DUE_SOON') and b.visibility='PUBLISHED' customer
              from batch b join claimed using(order_id,obligation,revision,milestone)
            )
            insert into order_workflow_outbox(event_id,recipient_id,recipient_role,channel,milestone)
              select event_id,case when customer then user_id else manager_id end,case when customer then 'CUSTOMER' else 'MANAGER' end,
                'IN_APP','SLA:'||revision||':'||milestone from notices where customer or manager_id is not null
              on conflict do nothing
            """);
    }
}
