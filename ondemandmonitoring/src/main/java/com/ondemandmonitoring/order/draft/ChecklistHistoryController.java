package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders/{order}/checklist-history")
@PreAuthorize("hasAnyRole('CUSTOMER','MANAGER') and @orderAuthorizationService.canViewOrder(#order)")
@RequiredArgsConstructor
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class ChecklistHistoryController {
  private final JdbcTemplate db;
  public record Entry(long revision,UUID scopeId) {}
  public record Detail(long revision,UUID scopeId,List<Map<?,?>> items,List<Map<?,?>> requests,
                       List<Map<?,?>> lineage) {}

  @GetMapping
  public ApiResponse<List<Entry>> history(@PathVariable String order) {
    return ApiResponse.ok(db.query("""
        select revision,(to_jsonb(r)->>'scope_revision_id')::uuid from order_checklist_revisions r
        where order_id=?
        union all
        select distinct i.checklist_revision,null::uuid from order_checklist_items i
        where i.order_id=? and not exists(select from order_checklist_revisions r
            where r.order_id=i.order_id and r.revision=i.checklist_revision)
        order by revision desc
        """,(r,i)->new Entry(r.getLong(1),r.getObject(2,UUID.class)),order,order));
  }

  private List<Map<?,?>> rows(String sql,Object...args) {
    return db.query(sql,(r,i)->ScopeRepository.JSON.readValue(r.getString(1),Map.class),args);
  }

  @GetMapping("/{revision}")
  public ApiResponse<Detail> detail(@PathVariable String order,@PathVariable long revision) {
    var entry=history(order).getData().stream().filter(e->e.revision()==revision).findFirst()
        .orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
    if(entry.scopeId()==null) {
      var legacy=rows("""
          select jsonb_build_object('id',id,'key',coalesce(source_checklist_id,id),'title',content,
            'description',description_snapshot,
            'expectedOutputs',coalesce(nullif(expected_outputs_snapshot,'')::jsonb,'[]'::jsonb),
            'images',minimum_image_count,'videos',minimum_video_count,'sources','[]'::jsonb)
          from order_checklist_items where order_id=? and checklist_revision=? order by display_order,id
          """,order,revision);
      return ApiResponse.ok(new Detail(revision,null,legacy,List.of(),List.of()));
    }
    var items=rows("""
        select jsonb_build_object('id',i.id,'key',i.item_key,'title',i.content,'objectId',i.object_id,
          'objectName',v.item->>'name','sourceType',i.source_type,
          'description',i.description_snapshot,
          'expectedOutputs',coalesce(nullif(i.expected_outputs_snapshot,'')::jsonb,'[]'::jsonb),
          'images',i.minimum_image_count,'videos',i.minimum_video_count,
          'seconds',(select sum((g.requirement->'totals'->>'seconds')::int)
             from order_checklist_evidence_requirements g where g.scope_id=i.scope_revision_id and g.item_key=i.item_key),
          'sources',(select jsonb_agg(jsonb_build_object('applicationId',s.application_id,'code',s.code,
             'intent',s.source->>'intent','name',r.snapshot->'serviceNames'->(s.source->>'serviceId'),
             'notes',s.source->>'notes') order by s.application_id)
             from order_checklist_item_sources s where s.scope_id=i.scope_revision_id and s.item_key=i.item_key),
          'groups',(select jsonb_agg(jsonb_build_object('key',g.group_key,'totals',g.requirement->'totals',
             'angles',g.requirement->'angles') order by g.group_key)
             from order_checklist_evidence_requirements g where g.scope_id=i.scope_revision_id and g.item_key=i.item_key),
          'points',(select count(*) from order_checklist_poi_requirements p
             where p.scope_id=i.scope_revision_id and p.item_key=i.item_key))
        from order_checklist_items i join order_checklist_revisions r on r.scope_revision_id=i.scope_revision_id
        join order_monitoring_object_versions v on v.revision_id=i.scope_revision_id and v.object_id=i.object_id
        where i.order_id=? and i.scope_revision_id=? and i.source_type<>'CUSTOMER_CUSTOM' order by i.display_order
        """,order,entry.scopeId());
    var requests=rows("""
        select jsonb_build_object('id',request_id,'name',request#>>'{original,name}',
           'description',request#>>'{original,description}','angles',request#>>'{original,angles}',
           'location',request#>>'{original,location}',
           'kind',request#>>'{original,kind}','targets',request#>'{original,targets}',
           'expectedResult',request#>>'{original,expectedResult}','priority',request#>>'{original,priority}',
           'images',request#>'{original,images}','videos',request#>'{original,videos}',
           'seconds',request#>'{original,seconds}','adviceFields',request#>'{original,adviceFields}')
        from order_custom_checklist_requests where scope_id=? order by request_id
        """,entry.scopeId());
    var links=rows("""
        select jsonb_build_object('from',from_id,'to',to_id,'revision',from_revision,'relation',relation)
        from order_checklist_item_lineage where order_id=? and to_revision=? order by from_id,to_id
        """,order,revision);
    return ApiResponse.ok(new Detail(revision,entry.scopeId(),items,requests,links));
  }
}
