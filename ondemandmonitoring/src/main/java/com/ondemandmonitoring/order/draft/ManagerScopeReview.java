package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.dto.response.OrderCreateResponse;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.*;
import com.ondemandmonitoring.order.objectservice.ObjectServicePolicy.Action;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnExpression("(${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false})"
    + " and ${odms.object-services.read-enabled:false} and ${odms.object-services.review-enabled:false}")
public class ManagerScopeReview {
  private final JdbcTemplate db;
  private final ScopeRepository scopes;

  public record Filters(boolean outside, boolean advice, boolean changed, boolean actionRequired,
                        boolean resolved) {}
  public record Issue(UUID objectId, UUID applicationId, UUID groupId, String type, String context,
      String severity, String status, String internalNote, UUID previousRevision, boolean suggestReuse) {}
  public record Report(UUID revision, int groups, long open, List<Issue> issues) {}

  // All manager list endpoints use the same authorized rows and their exact revision IDs.
  public List<OrderCreateResponse> summarize(List<OrderCreateResponse> rows) {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null || !auth.isAuthenticated() ||
        auth.getAuthorities().stream().noneMatch(a -> "ROLE_MANAGER".equals(a.getAuthority()))) return rows;
    var byId = new HashMap<UUID,OrderCreateResponse>();
    for (var row : rows) if (row.getServiceModel()==Model.OBJECT_SERVICES && row.getScopeRevisionId()!=null)
      byId.put(row.getScopeRevisionId(),row);
    if (byId.isEmpty()) return rows;
    new NamedParameterJdbcTemplate(db).query("""
        select r.id,r.order_id,r.revision>1 changed,count(*) filter(where i.status='OPEN') pending,
          bool_or(i.issue_type='OUTSIDE') outside_rule,
          bool_or(i.issue_type in ('CHECKLIST_ADVICE','OUTPUT_ADVICE')) advice,
          bool_or(i.severity='ACTION_REQUIRED' and i.status='OPEN') urgent,
          bool_or(i.status='RESOLVED') resolved
        from order_scope_revisions r left join odms_review_feed i on i.revision_id=r.id
        where r.id in (:ids) and r.fingerprint_version=2 group by r.id
        """,Map.of("ids",byId.keySet()),rs -> {
          var row=byId.get(rs.getObject("id",UUID.class));
          if (!rs.getString("order_id").equals(row.getId())) return;
          var s=row.getServiceSummary();
          row.setServiceSummary(new OrderServiceSummary(s.serviceModel(),s.objectCount(),
              s.distinctCatalogServiceCount(),s.serviceApplicationCount(),s.customRequestCount(),
              s.serviceNames(),rs.getInt("pending")));
          row.setManagerReview(new Filters(rs.getBoolean("outside_rule"),rs.getBoolean("advice"),
              rs.getBoolean("changed"),rs.getBoolean("urgent"),rs.getBoolean("resolved")));
        });
    return rows;
  }

  @GetMapping("/api/orders/{order}/scope-revisions/{revision}/review-issues")
  @PreAuthorize("hasRole('MANAGER') and @orderAuthorizationService.canViewOrder(#order)")
  public ApiResponse<Report> issues(@PathVariable String order,@PathVariable UUID revision) {
    var snapshot=scopes.read(order,revision);
    if (!snapshot.body().v2()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    var issues=new ArrayList<>(db.query("""
        select i.*,prev.revision_id as prior,
          prev.status='RESOLVED' and prev.fingerprint=i.fingerprint and i.status='OPEN' as reusable
        from odms_review_feed i join order_scope_revisions r on r.id=i.revision_id
        left join order_scope_revisions p on p.order_id=i.order_id and p.revision=r.revision-1
        left join order_review_issues prev on prev.revision_id=p.id and prev.target_type=i.target_type
          and prev.target_id=i.target_id and prev.issue_type=i.issue_type and prev.context_key=i.context_key
        where i.order_id=? and i.revision_id=? order by i.severity,i.group_id,i.object_id,i.issue_type,i.context_key
        """,(rs,n)->new Issue(rs.getObject("object_id",UUID.class),rs.getObject("application_id",UUID.class),
            rs.getObject("group_id",UUID.class),rs.getString("issue_type"),rs.getString("context_key"),
            rs.getString("severity"),rs.getString("status"),rs.getString("internal_note"),
            rs.getObject("prior",UUID.class),rs.getBoolean("reusable")),order,revision));
    int groups=(int)issues.stream().map(Issue::groupId).distinct().count();
    long open=issues.stream().filter(i->"OPEN".equals(i.status())).count();
    var body=snapshot.body();
    var objects=ScopeRepository.items(body);
    for (var zone:snapshot.report().zones()) {
      if ("MANUAL".equals(zone.source()) && objects.get(zone.id()).shape()!=OrderDraft.Shape.WHOLE_AREA)
        issues.add(info(zone.id(),null,"MANUAL",""));
    }
    for (var pair:snapshot.report().pairs())
      if (pair.signature()!=null && body.reasons().containsKey(pair.signature()))
        issues.add(info(pair.a(),null,"OVERLAP",body.reasons().get(pair.signature())));
    if (body.objects().size()>=15 || body.serviceApplications().size()>=40)
      issues.add(info(null,null,"LARGE",""));
    for (var a:body.serviceApplications())
      snapshot.serviceSnapshot().applications().get(a.applicationId()).exceptions().forEach((other,rule)->{
        if (rule.action()==Action.WARNING && other.toString().compareTo(a.applicationId().toString())<0)
          issues.add(info(a.objectId(),a.applicationId(),"PAIR_WARNING",other.toString()));
      });
    return ApiResponse.ok(new Report(revision,groups,open,issues));
  }

  private static Issue info(UUID object,UUID application,String type,String context) {
    return new Issue(object,application,null,type,context,"INFO",null,null,null,false);
  }
}
