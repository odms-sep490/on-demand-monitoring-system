package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.order.policy.OrderPolicyService;
import com.ondemandmonitoring.order.policy.OrderPolicyReference;
import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.files.OrderFiles;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.workflow.OrderWorkflowService;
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

import static com.ondemandmonitoring.order.draft.ScopeRepository.*;

@RestController
@RequiredArgsConstructor
@PreAuthorize("hasRole('CUSTOMER')")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.files-enabled","odms.order-v2.preflight-enabled",
    "odms.order-v2.submit-enabled","odms.objects.wizard-enabled","odms.object-services.read-enabled",
    "odms.object-services.draft-enabled","odms.object-checklists.enabled","odms.object-checklists.draft-enabled"},havingValue="true")
public class OrderSubmission {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver actor;
    private final OrderPreflight checks;
    private final OrderFiles files;
    private final OrderWorkflowService workflow;
    private final ScopeRepository scopes;
    private final OrderDraftRepository drafts;
    private final ObjectCatalogService catalog;
    private final MonitoringAreaService areas;
    private final OrderPolicyService policies;

    public record Submit(@Positive long version,@Positive long revision,@NotNull UUID operationId,
                         @PositiveOrZero Long orderVersion,boolean confirmChanges,
                         @NotNull @Valid OrderPolicyReference policyConsent) {}
    public record Receipt(String orderId,String code,UUID scopeId,long revision) {}
    public record Edit(UUID id,long version) {}

    private static ApiException conflict(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}

    private record PendingDraft(UUID id,String status,long version,String submittedBody) {}

    private PendingDraft lockPendingDraft(String order,long version) {
        var rows=db.query("""
            select d.id,d.status,d.version,r.snapshot->>'body' as submitted_body
            from orders o join order_workflows w on w.order_id=o.id
             join order_submission_sources s on s.order_id=o.id join order_drafts d on d.id=s.draft_id
             join order_scope_heads h on h.order_id=o.id
             left join order_submission_receipts r
               on r.order_id=o.id and r.draft_id=d.id and r.scope_id=h.current_id
            where o.id=? and o.user_id=? and d.user_id=o.user_id and d.order_id=o.id and o.version=?
              and h.current_id=d.base_scope_revision_id and o.order_status='PENDING' and w.stage='SUBMITTED'
              and w.manager_id is null and d.status in ('CONVERTED','ACTIVE') for update of o,w,d
            """,(rs,i)->new PendingDraft(
                rs.getObject("id",UUID.class),
                rs.getString("status"),
                rs.getLong("version"),
                rs.getString("submitted_body")),
            order,actor.getCurrentUserId(),version);
        if(rows.size()!=1) throw conflict();
        return rows.getFirst();
    }

    @PostMapping("/api/orders/{order}/pending-revision")
    @Transactional
    public ApiResponse<Edit> edit(@PathVariable String order,@RequestParam long version) {
        var draft=lockPendingDraft(order,version);
        long next=draft.version();
        boolean hasSnapshot=draft.submittedBody()!=null;
        if("CONVERTED".equals(draft.status()) || hasSnapshot) {
            db.update("""
                update order_drafts set status='ACTIVE',
                    body=coalesce(?::jsonb,body),
                    schema_version=case when ?::jsonb is not null then 3 else schema_version end,
                    version=version+1,updated_at=now(),expires_at=now()+interval '30 days'
                where id=?
                """,draft.submittedBody(),draft.submittedBody(),draft.id());
            next++;
        }
        return ApiResponse.ok(new Edit(draft.id(),next));
    }

    @DeleteMapping("/api/orders/{order}/pending-revision")
    @Transactional
    public ApiResponse<Edit> cancelEdit(@PathVariable String order,@RequestParam long version) {
        var draft=lockPendingDraft(order,version);
        long next=draft.version();
        if("ACTIVE".equals(draft.status())) {
            db.update("""
                update order_drafts set status='CONVERTED',
                    body=coalesce(?::jsonb,body),
                    schema_version=case when ?::jsonb is not null then 3 else schema_version end,
                    version=version+1,updated_at=now()
                where id=?
                """,draft.submittedBody(),draft.submittedBody(),draft.id());
            next++;
        }
        return ApiResponse.ok(new Edit(draft.id(),next));
    }

    @GetMapping("/api/order-drafts/{id}/receipt/{operation}")
    public ApiResponse<Receipt> receipt(@PathVariable UUID id,@PathVariable UUID operation) {
        return ApiResponse.ok(find(id,operation,null).orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND)));
    }

    private Optional<Receipt> find(UUID id,UUID operation,String hash) {
        return db.query("""
             select r.order_id,o.order_code,r.scope_id,r.checklist_revision,r.request_hash,r.draft_id
             from order_submission_receipts r join orders o on o.id=r.order_id
             where r.actor_id=? and r.operation_id=? and o.user_id=r.actor_id
             """,(r,i)->{
                if(!id.equals(r.getObject(6)) || hash!=null && !hash.equals(r.getString(5))) throw conflict();
                return new Receipt(r.getString(1),r.getString(2),r.getObject(3,UUID.class),r.getLong(4));
             },actor.getCurrentUserId(),operation).stream().findFirst();
    }

    @PostMapping("/api/order-drafts/{id}/submit-v3")
    @Transactional
    public ApiResponse<Receipt> submit(@PathVariable UUID id,@RequestBody @Valid Submit input) {
        String user=actor.getCurrentUserId();
        if(!workflow.readable()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        String hash=digest(List.of(id,input));
        db.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))",user+"/"+input.operationId);
        var existing=find(id,input.operationId,hash);
        if(existing.isPresent()) return ApiResponse.ok(existing.get());
        var source=db.queryForList("select order_id from order_submission_sources where draft_id=?",String.class,id);
        if(source.isEmpty()) {
            if(input.orderVersion!=null || input.confirmChanges) throw conflict();
            persist(id,input,user,hash,UUID.randomUUID().toString(),false);
        } else {
            if(input.orderVersion==null || !input.confirmChanges) throw conflict();
            String order=source.getFirst();
            workflow.revisePending(order,input.orderVersion,input.operationId,()->persist(id,input,user,hash,order,true));
        }
        return ApiResponse.ok(find(id,input.operationId,hash).orElseThrow());
    }

    private void persist(UUID id,Submit input,String user,String hash,String order,boolean editing) {
        var acceptance=policies.accept(input.policyConsent(),user);
        var checked=checks.recheck(id,input.version,input.revision,input.operationId);
        var context=checked.context();
        var d=context.details();
        var body=checked.prepared().scope();
        var doc=checked.prepared().document();
        var region=areas.checkRegion(MonitoringAreaService.parse(body.area().coverageArea()));
        var report=DraftGeometry.inspect(body,catalog.catalog(),drafts.origins(id),null,null,0);
        var selection=catalog.selection();
        String polygon=json(body.area().coverageArea());
        var head=scopes.head(order);
        if(editing!=(head!=null) || db.queryForList("""
            select id from order_drafts where id=? and order_id is not distinct from cast(? as varchar)
              and base_scope_revision_id is not distinct from cast(? as uuid)
            """,id,editing?order:null,head).isEmpty()) throw conflict();
        files.seal(context.round());
        if(!editing) {
            String code="ORD-"+LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                    +"-"+UUID.randomUUID().toString().substring(0,6).toUpperCase(Locale.ROOT);
            db.update("""
                insert into orders(id,order_code,user_id,service_model,checklist_model,order_status,version,created_at,
                  checklist_revision,start_time,end_time,data_retention_days,address,target_area,point,
                  policy_version,policy_content_hash,policy_locale,policy_accepted_by,policy_accepted_at,policy_snapshot)
                select ?,?,?,'OBJECT_SERVICES','OBJECT_BASED','PENDING',0,now(),0,?,?,30,?,
                  g,ST_PointOnSurface(g),?,?,?,?,?,? from (select ST_SetSRID(ST_GeomFromGeoJSON(?),4326) g) a
                """,order,code,user,d.startTime(),d.endTime(),body.area().address(),
                    acceptance.getVersion(),acceptance.getContentHash(),acceptance.getLocale(),
                    acceptance.getAcceptedBy(),java.sql.Timestamp.from(acceptance.getAcceptedAt()),acceptance.getSnapshot(),polygon);
            db.update("""
                insert into order_execution_plans(id,order_id,status,revision,version,created_at)
                values (?,?,'DRAFT',0,0,now())
                """,UUID.randomUUID().toString(),order);
            db.update("""
                insert into order_flight_area_reviews(id,order_id,created_at,version,legal_review_status)
                values (?,?,now(),0,'NOT_REVIEWED')
                on conflict(order_id) do nothing
                """,UUID.randomUUID().toString(),order);
            db.update("""
                insert into order_flight_compliance(id,order_id,created_at,version,monitoring_authorization_confirmed)
                values (?,?,now(),0,false)
                on conflict(order_id) do nothing
                """,UUID.randomUUID().toString(),order);
        }
        long revision=db.queryForObject("select checklist_revision+1 from orders where id=?",Long.class,order);
        UUID sid=scopes.append(order,user,editing?"CUSTOMER_REVISED":"CREATED",editing?scopes.read(order,head):null,
                body,selection,region,report,scope->ChecklistProjection.write(db,order,revision,user,scope,doc,id,input.version,input.operationId));
        if(db.update("""
            update orders set checklist_revision=?,checklist_snapshot_at=now(),version=version+?,
              address=?,target_area=g,point=ST_PointOnSurface(g),preferred_date_from=?,preferred_date_to=?,
              start_time=?,end_time=?,site_contact_name=?,site_contact_phone=?,updated_at=now()
            from (select ST_SetSRID(ST_GeomFromGeoJSON(?),4326) g) a
            where id=? and (order_status='PENDING' or (? and order_status='UNDER_REVIEW')) and checklist_revision=?
            """,revision,editing?1:0,body.area().address(),d.fromDate(),d.toDate(),d.startTime(),d.endTime(),d.contact().strip(),
                d.phone().replaceAll("[ .()-]",""),polygon,order,editing,revision-1)!=1) throw conflict();
        var site=d.site();
        if(site!=null) {
            db.update("""
                update orders set description=?,flight_purpose=?,access_notes=?
                where id=?
                """,site.description(),site.purpose().strip(),site.accessNotes().strip(),order);
            // Customer revisions must never overwrite operational data or legacy permits.
            db.update("""
                insert into order_flight_compliance(id,order_id,created_at,version,monitoring_relationship,
                   monitoring_authorization_confirmed)
                values(?,?,now(),0,?,?)
                on conflict(order_id) do update set monitoring_relationship=excluded.monitoring_relationship,
                   monitoring_authorization_confirmed=excluded.monitoring_authorization_confirmed,
                   updated_at=now(),version=order_flight_compliance.version+1
                """,UUID.randomUUID().toString(),order,site.relationship().name(),site.authorized());
        }
        if(!editing) {
            scopes.submitted(order,sid,user,"CREATED",id,input.operationId,hash);
            workflow.initialize(order,null,input.operationId);
            db.update("insert into order_submission_sources(draft_id,order_id) values(?,?)",id,order);
        } else {
            scopes.submitted(order,sid,user,"CUSTOMER_REVISED",null,input.operationId,hash);
            if(db.update("update order_drafts set status='CONVERTED',base_scope_revision_id=?,updated_at=now() where id=? and status='ACTIVE'",
                    sid,id)!=1) throw conflict();
        }
        if(db.update("""
            insert into order_submission_receipts(draft_id,draft_version,order_id,scope_id,checklist_revision,
              actor_id,operation_id,request_hash,snapshot)
            select d.id,d.version,?,?,?, ?,?,?,jsonb_build_object('body',d.body,'review',to_jsonb(p),'previous',cast(? as uuid))
            from order_drafts d join order_preflight p on p.draft_id=d.id and p.draft_version=d.version
            where d.id=? and d.version=? and p.revision=? and p.confirmation_hash is not null
            """,order,sid,revision,user,input.operationId,hash,head,id,input.version,input.revision)!=1) throw conflict();
    }
}
