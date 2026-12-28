package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.files.OrderFiles;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;

@RestController
@RequestMapping("/api/order-offline/{id}")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.files-enabled",
    "odms.order-v2.offline-confirmation-enabled"},havingValue="true")
@PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
@RequiredArgsConstructor
public class OfflineConfirmations {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final OrderWorkflowService flow;
    private final WorkflowFeatures flags;
    private final OrderFiles files;
    private static final JsonMapper JSON=JsonMapper.builder().build();

    public record Ref(@NotNull UUID offer,long version,@NotBlank String fingerprint){}
    public record Scan(@NotNull UUID round,@NotNull @PastOrPresent Instant signedAt,boolean witnessed){}
    public record Review(@NotNull UUID round,@NotBlank String fingerprint,@NotNull Boolean approved,
                         @NotBlank @Size(max=500) String reason){}
    public record Evidence(UUID round,UUID file,Instant signedAt,String rejection){}
    public record Page(Ref ref,int number,Instant issuedAt,ScopeOffers.Line[] changes,Evidence evidence,String lastRejection){}
    private record Context(State state,Actor actor,UUID scope,Page page){}

    private static ApiException stale(){return new ApiException(ErrorCode.CONCURRENT_UPDATE);}
    private static void permit(boolean ok){if(!ok)throw new ApiException(ErrorCode.ACCESS_DENIED);}

    private Context current(String id,RoleCode required){
        if(!flags.filesEnabled("CONFIRMATION"))throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var s=flow.load(id,true).orElseThrow(OfflineConfirmations::stale);
        var u=users.getCurrentUser();
        var a=new Actor(u.getId(),u.getRole().getCode());
        permit((required==null||a.role()==required)&&!a.id().equals(s.customer())&&
            (a.role()==RoleCode.ADMIN?!a.id().equals(s.manager()):a.role()==RoleCode.MANAGER&&a.id().equals(s.manager())));
        permit(!db.queryForList("""
            select u.id from users u join roles r on r.role_id=u.role_id
            where u.id=? and u.is_active and r.is_active and r.code=? for share of u,r
            """,a.id(),a.role().name()).isEmpty());
        var c=db.query("""
            select v.*,x.round_id,x.file_id,x.signed_at,x.reason,
              (select d.reason from order_offline_confirmations c join order_scan_reviews d using(round_id)
               where c.offer_id=v.offer_id and c.manager_id=v.manager_id and not d.approved
               order by d.reviewed_at desc limit 1) as last_rejection
            from odms_live_offline_offers v
            join order_scope_heads h on h.order_id=v.order_id and h.current_id=v.scope_id
            left join lateral (
              select c.round_id,f.file_id,f.signed_at,d.reason from order_offline_confirmations c
              left join order_signed_scans f using(round_id) left join order_scan_reviews d using(round_id)
              where (c.offer_id,c.offer_version,c.customer_id,c.manager_id)=(v.offer_id,v.version,v.customer_id,v.manager_id)
              order by c.opened_at desc limit 1
            ) x on true where v.order_id=? and not exists(select from order_scope_rework where offer_id=v.offer_id) for share of h
            """,(r,i)->{
            var round=r.getObject("round_id",UUID.class);
            var signed=r.getTimestamp("signed_at");
            var evidence=round==null?null:new Evidence(round,r.getObject("file_id",UUID.class),
                signed==null?null:signed.toInstant(),r.getString("reason"));
            return new Context(s,a,r.getObject("scope_id",UUID.class),new Page(
                new Ref(r.getObject("offer_id",UUID.class),r.getLong("version"),r.getString("fingerprint")),
                r.getInt("number"),r.getTimestamp("issued_at").toInstant(),
                JSON.readValue(r.getString("proposed"),ScopeOffers.Line[].class),evidence,r.getString("last_rejection")));
        },id).stream().findFirst().orElseThrow(OfflineConfirmations::stale);
        ScopeOffers.ready(db,id,c.scope);
        return c;
    }

    private static Evidence pending(Context c,UUID round){
        var e=c.page.evidence;
        if(e==null||!e.round.equals(round)||e.file==null||e.rejection!=null)throw stale();
        return e;
    }

    @GetMapping
    @Transactional
    public ApiResponse<Page> get(@PathVariable String id){
        var c=current(id,null);
        var e=c.page.evidence;
        if(c.actor.role()==RoleCode.ADMIN&&(e==null||e.file==null||e.rejection!=null))return ApiResponse.ok(null);
        return ApiResponse.ok(c.page);
    }

    @PostMapping("/open")
    @Transactional
    public ApiResponse<Page> open(@PathVariable String id,@Valid @RequestBody Ref ref){
        var c=current(id,RoleCode.MANAGER);
        if(!ref.equals(c.page.ref))throw stale();
        if(c.page.evidence!=null&&c.page.evidence.rejection==null)return ApiResponse.ok(c.page);
        var round=UUID.randomUUID();
        files.provision(round,"CONFIRMATION",null,id,c.scope,null,Map.of(ref.offer,true));
        db.update("""
            insert into order_offline_confirmations(round_id,offer_id,offer_version,manager_id,customer_id)
            values(?,?,?,?,?)
            """,round,ref.offer,ref.version,c.actor.id(),c.state.customer());
        return ApiResponse.ok(current(id,RoleCode.MANAGER).page);
    }

    @PostMapping("/submit")
    @Transactional
    public ApiResponse<Page> submit(@PathVariable String id,@Valid @RequestBody Scan scan){
        var c=current(id,RoleCode.MANAGER);
        var e=c.page.evidence;
        if(e==null||!e.round.equals(scan.round)||e.rejection!=null||e.file!=null)throw stale();
        if(!scan.witnessed||scan.signedAt.isBefore(c.page.issuedAt)||scan.signedAt.isAfter(Instant.now()))
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        files.seal(e.round);
        if(db.update("""
            insert into order_signed_scans(round_id,file_id,signed_at)
            select round_id,id,? from order_files where round_id=? and uploader_id=? and state='READY' and mime='application/pdf'
            """,java.sql.Timestamp.from(scan.signedAt),e.round,c.actor.id())!=1)throw stale();
        return ApiResponse.ok(current(id,RoleCode.MANAGER).page);
    }

    @GetMapping("/{round}/scan.pdf")
    public org.springframework.http.ResponseEntity<byte[]> download(@PathVariable String id,@PathVariable UUID round)
            throws java.io.IOException{
        var c=current(id,RoleCode.ADMIN);
        var e=pending(c,round);
        return ScopeOffers.pdf("signed-"+round,files.download(new OrderFiles.Slot(round,c.page.ref.offer),e.file).bytes());
    }

    @PostMapping("/review")
    @Transactional
    public ApiResponse<Boolean> review(@PathVariable String id,@Valid @RequestBody Review input){
        var c=current(id,RoleCode.ADMIN);
        var e=pending(c,input.round);
        var ref=c.page.ref;
        if(!ref.fingerprint.equals(input.fingerprint))throw stale();
        db.update("insert into order_scan_reviews(round_id,reviewer_id,approved,reason) values(?,?,?,?)",
            e.round,c.actor.id(),input.approved,input.reason.strip());
        if(input.approved){
            var s=c.state;
            db.update("insert into order_scope_confirmations(offer_id,customer_id,fingerprint,statement) values(?,?,?,?)",
                ref.offer,s.customer(),ref.fingerprint,"Khách hàng đã ký trực tiếp lúc "+e.signedAt+
                ". Quản trị viên đã đối chiếu bản ký với đề xuất này. Đây chưa phải chấp nhận báo giá.");
            if(db.update("""
                update order_scope_offer_states set state='CONFIRMED',version=version+1,closed_at=clock_timestamp()
                where offer_id=? and version=? and state='OPEN'
                """,ref.offer,ref.version)!=1)throw stale();
            flow.advance(UUID.randomUUID(),new Command(id,s.orderVersion(),s.workflowVersion(),Action.VERIFY_CONFIRMATION,
                ref.offer,null,null,null),null,(locked,command)->{});
        }
        return ApiResponse.ok(input.approved);
    }
}
