package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.*;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Action;

public final class SurveyPlanning {
    private SurveyPlanning(){}
    public enum Decision { REQUIRED, RECOMMENDED, WAIVED, REUSED }
    public record Choice(@NotNull UUID applicationId,@NotNull Decision decision,
                         @Size(max=500) String reason,UUID reportId) {}
    public record Policy(@PositiveOrZero long version,@Min(80) @Max(100) int coverage,
                         @Min(1) @Max(365) int ageDays,@Min(0) @Max(180) int travelMinutes,boolean waiver) {}
    static Policy policy(JdbcTemplate db){
        return db.queryForObject("""
            select version,coverage,age_days,travel_minutes,waiver from order_survey_policy order by version desc limit 1
            """,(r,i)->new Policy(r.getLong(1),r.getInt(2),r.getInt(3),r.getInt(4),r.getBoolean(5)));
    }

    // Restrict candidates to catalog services actually surveyed, never chain a reused target.
    static List<Map<String,Object>> candidates(JdbcTemplate db,UUID scope,Policy policy){
        return db.queryForList("""
            with current_site as (
              select a.*,v.boundary,o.user_id,o.flight_purpose from order_object_services a
              join order_monitoring_object_versions v using(revision_id,object_id,order_id)
              join orders o on o.id=a.order_id where a.revision_id=? and a.service_id is not null
            )
            select distinct on (a.application_id) a.application_id,d.id report_id,t.application_id source_application,
              f.conditions source_conditions,ST_AsGeoJSON(b.boundary) covered,
              least(d.valid_until,d.surveyed_on+?::int,fr.valid_until) effective_until,
              ST_Equals(a.boundary,b.boundary) exact_area,d.revision,d.surveyed_on
            from current_site a
            join orders prev on prev.user_id=a.user_id and prev.flight_purpose is not distinct from a.flight_purpose
            join order_feasibility_reviews fr on fr.order_id=prev.id
            join order_survey_report_revisions d on d.case_id=fr.id
            join order_survey_report_coverage c on c.report_id=d.id
            join order_survey_targets t on t.case_id=d.case_id and t.application_id=c.application_id
            join order_feasibility_targets f on f.review_id=d.case_id and f.object_id=t.object_id
            join order_object_services old on old.revision_id=t.scope_id and old.application_id=t.application_id
            join order_monitoring_object_versions b on b.revision_id=t.scope_id and b.object_id=t.object_id
            where t.decision in ('REQUIRED','RECOMMENDED') and f.accessible and f.feasible
              and old.service_id=a.service_id and old.application-'applicationId'-'objectId'=a.application-'applicationId'-'objectId'
              and d.revoked_at is null and d.finalized_at<=now()
              and not exists(select from order_survey_report_revisions newer where newer.case_id=d.case_id and newer.revision>d.revision)
              and (now() at time zone 'Asia/Ho_Chi_Minh')::date between d.surveyed_on and least(d.valid_until,d.surveyed_on+?::int,fr.valid_until)
              and a.boundary && b.boundary and (ST_Covers(b.boundary,a.boundary) or
                (ST_Area(a.boundary::geography)>0 and ST_Area(ST_Intersection(a.boundary,b.boundary)::geography)*100
                    >=?*ST_Area(a.boundary::geography)))
            order by a.application_id,ST_Equals(a.boundary,b.boundary) desc,d.surveyed_on desc,d.id,t.application_id
            """,scope,policy.ageDays,policy.ageDays,policy.coverage);
    }

    private static void check(boolean valid){if(!valid)throw new ApiException(ErrorCode.INVALID_REQUEST);}
    static Action plan(JdbcTemplate db,OrderFeasibility.Input in){
        var policy=policy(db);
        if(in.policyVersion()!=null && in.policyVersion()!=policy.version)throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        var choices=new HashMap<UUID,Choice>();
        if(in.choices()!=null)for(var choice:in.choices())check(choices.put(choice.applicationId,choice)==null);
        var rows=db.queryForList("""
            select a.application_id,a.object_id,t.conditions from order_object_services a
            join order_feasibility_targets t on t.scope_id=a.revision_id and t.object_id=a.object_id
            where t.review_id=?
            """,in.operation());
        check(!rows.isEmpty() && rows.stream().map(r->r.get("object_id")).distinct().count()==in.targets().size());
        if(in.choices()!=null)check(choices.size()==rows.size());
        var eligible=new HashMap<Object,Map<String,Object>>();
        if(!choices.isEmpty()){
            db.queryForList("""
                select id from order_survey_report_revisions where id=any(?::uuid[]) order by id for share
                """,(Object)choices.values().stream().map(Choice::reportId).filter(Objects::nonNull).toArray(UUID[]::new));
            for(var r:candidates(db,in.scope(),policy))eligible.put(r.get("application_id"),r);
        }
        db.update("insert into order_survey_cases(id,scope_id,policy_version) values(?,?,?)",in.operation(),in.scope(),policy.version);
        boolean visit=false,reused=false;
        for(var row:rows){
            var app=(UUID)row.get("application_id");
            var choice=in.choices()==null?new Choice(app,Decision.REQUIRED,null,null):choices.get(app);
            check(choice!=null);
            String reason=choice.reason;
            var source=eligible.get(app);
            boolean exempt=choice.decision==Decision.WAIVED || choice.decision==Decision.REUSED;
            if(choice.decision!=Decision.REQUIRED){
                check(in.policyVersion()!=null && reason!=null && !reason.isBlank() && source!=null);
                check(source.get("source_conditions").equals(row.get("conditions")));
                check(source.get("report_id").equals(choice.reportId));
                if(choice.decision==Decision.WAIVED)check(policy.waiver && Boolean.TRUE.equals(source.get("exact_area")));
            }else check(choice.reportId==null);
            if(!exempt)visit=true;
            if(choice.decision==Decision.REUSED)reused=true;
            db.update("""
                insert into order_survey_targets(case_id,scope_id,object_id,application_id,decision,reason,report_id,source_application,effective_until)
                values(?,?,?,?,?,?,?,?,?)
                """,in.operation(),in.scope(),row.get("object_id"),app,choice.decision.name(),
                    reason==null || reason.isBlank()?row.get("conditions"):reason,exempt?choice.reportId:null,
                    exempt?source.get("source_application"):null,exempt?source.get("effective_until"):null);
        }
        return visit?Action.REQUIRE_SURVEY:reused?Action.REUSE_SURVEY:Action.WAIVE_SURVEY;
    }
}
