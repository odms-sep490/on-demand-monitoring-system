package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;
import static com.ondemandmonitoring.order.draft.ScopeRepository.json;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Disposable database only. Never calls live order submission, integrations or billing. */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name={"odms.object-checklists.snapshot-sandbox","odms.object-checklists.enabled",
    "odms.object-checklists.draft-enabled","odms.object-services.draft-enabled","odms.object-services.read-enabled",
    "odms.objects.wizard-enabled"},havingValue="true")
public class ChecklistSnapshotSandbox {
  private final JdbcTemplate db;
  private final ScopeRepository scopes;
  private final ChecklistDraftService drafts;
  private final DraftValidator validator;
  private final OrderDraftRepository repository;
  private final ObjectCatalogService catalog;
  private final MonitoringAreaService areas;
  private final AuthenticatedUserResolver actor;

  public record Submit(@Positive long version,@NotNull UUID operationId) {}
  public record Receipt(String orderId,long revision,UUID scopeId) {}

  @PostMapping("/api/order-drafts/{id}/checklists/sandbox-snapshots")
  @PreAuthorize("hasRole('CUSTOMER')")
  @Transactional
  public ApiResponse<Receipt> submit(@PathVariable UUID id,@RequestBody @Valid Submit input) {
    if (!ChecklistTrialGuard.enabled(db))
      throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    var user=actor.getCurrentUserId();
    scopes.lock(id,user);
    var existing=db.query("""
        select order_id,revision,scope_revision_id,draft_version from order_checklist_revisions
        where draft_id=? and operation_id=? and actor_id=?
        """,(r,i)->{
          if(input.version()!=r.getLong(4)) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
          return new Receipt(r.getString(1),r.getLong(2),r.getObject(3,UUID.class));
        },id,input.operationId(),user);
    if(!existing.isEmpty()) return ApiResponse.ok(existing.getFirst());
    var prepared=drafts.prepareSnapshot(id,input.version(),input.operationId());
    var body=prepared.scope();
    var origins=repository.origins(id);
    var selection=catalog.selection();
    validator.validate(body,selection,origins);
    var report=DraftGeometry.inspect(body,catalog.catalog(),origins,null,null,0);
    require(report.zones().stream().allMatch(z->"INSIDE".equals(z.status()))
        && report.pairs().stream().noneMatch(p->"DENY".equals(p.decision()) ||
          "CONFIRM".equals(p.decision()) && body.reasons().getOrDefault(p.signature(),"").isBlank()),
        "Cần kiểm tra lại phạm vi đối tượng.");
    var assessment=areas.checkRegion(MonitoringAreaService.parse(body.area().coverageArea()));
    String order="sandbox-"+id;
    var head=scopes.head(order);
    if(head==null) {
      db.update("""
          insert into orders(id,user_id,service_model,checklist_model,order_status,version,created_at,
            checklist_revision,start_time,end_time,data_retention_days,address,target_area,point)
          select ?,?,'OBJECT_SERVICES','OBJECT_BASED','PENDING',0,now(),0,time '07:00',time '11:00',30,?,
            g,ST_PointOnSurface(g) from (select ST_SetSRID(ST_GeomFromGeoJSON(?),4326) g) a
          """,order,user,body.area().address(),json(body.area().coverageArea()));
      // Order detail readers expect the initial plan even before the first mission.
      db.update("""
          insert into order_execution_plans(id,order_id,status,revision,version,created_at)
          values (?,?,'DRAFT',0,0,now())
          """,UUID.randomUUID().toString(),order);
    }
    var versions=db.queryForList("""
        select checklist_revision from orders where id=? and user_id=? and checklist_model='OBJECT_BASED'
          and order_status='PENDING' for update
        """,Long.class,order,user);
    if(versions.size()!=1 || !db.queryForList("""
        select 1 from order_checklist_revisions where draft_id=? and draft_version>=?
        """,id,input.version()).isEmpty()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    long revision=versions.getFirst()+1;
    var previous=head==null?null:scopes.read(order,head);
    var doc=prepared.document();
    var scope=scopes.append(order,user,"CHECKLIST_SNAPSHOT",previous,body,selection,assessment,report,sid->{
      ChecklistProjection.write(db,order,revision,user,sid,doc,id,input.version(),input.operationId());
    });
    if(db.update("""
        update orders set checklist_revision=?,checklist_snapshot_at=now(),version=version+1
        where id=? and checklist_revision=?
        """,revision,order,revision-1)!=1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return ApiResponse.ok(new Receipt(order,revision,scope));
  }
}
