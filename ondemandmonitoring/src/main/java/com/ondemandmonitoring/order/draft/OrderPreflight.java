package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.files.OrderFiles;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import com.ondemandmonitoring.order.enums.MonitoringRelationship;
import com.ondemandmonitoring.order.enums.OrderPermitStatus;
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
@RequestMapping("/api/order-drafts/{id}/preflight")
@PreAuthorize("hasRole('CUSTOMER')")
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.files-enabled","odms.order-v2.preflight-enabled",
    "odms.objects.wizard-enabled","odms.object-services.read-enabled","odms.object-services.draft-enabled",
    "odms.object-checklists.enabled","odms.object-checklists.draft-enabled"},havingValue="true")
public class OrderPreflight {
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver actor;
    private final ChecklistDraftService drafts;
    private final DraftValidator validator;
    private final OrderDraftRepository repository;
    private final ObjectCatalogService catalog;
    private final MonitoringAreaService areas;
    private final OrderFiles files;

    public record Commitment(String code,String vi,String en) {}
    static final List<Commitment> TERMS=List.of(
        new Commitment("POLICY","Tôi xác nhận mục đích giám sát, đã đọc và đồng ý với điều khoản sử dụng và chính sách xử lý dữ liệu.",
                "I confirm the monitoring purpose, have read and agree to the terms of service and data processing policy."));
    static final String POLICY="P5-06-draft-1-"+digest(TERMS).substring(0,12);
    public record Site(@Size(max=2000) String description, @Size(max=200) String flightPurpose,
                       @Size(max=200) String otherPurpose, @Min(10) @Max(120) Integer altitudeM,
                       @Size(max=1000) String accessNotes, MonitoringRelationship relationship,
                       @Size(max=300) String otherRelationship, boolean authorized,
                       OrderPermitStatus permitStatus, @Size(max=80) String permitNumber,LocalDate permitExpiresOn) {
        String purpose() { return "OTHER".equals(flightPurpose) ? otherPurpose : flightPurpose; }
    }
    public record Details(LocalDate fromDate,LocalDate toDate,boolean flexible,Integer noticeHours,
                          @Size(max=120) String contact,@Size(max=32) String phone,@Size(max=25) String access,
                          boolean recurring,LocalTime startTime,LocalTime endTime,@Valid Site site) {
        Details customerDetails() {
            if (site == null) return this;
            var customerSite = new Site(site.description, site.flightPurpose, site.otherPurpose, null,
                    site.accessNotes, site.relationship, site.otherRelationship, site.authorized, null, null, null);
            return new Details(fromDate, toDate, flexible, noticeHours, contact, phone, access, recurring,
                    startTime, endTime, customerSite);
        }
        public Details(LocalDate fromDate,LocalDate toDate,boolean flexible,Integer noticeHours,String contact,
                       String phone,String access,boolean recurring,LocalTime startTime,LocalTime endTime) {
            this(fromDate,toDate,flexible,noticeHours,contact,phone,access,recurring,startTime,endTime,null);
        }
    }
    public record Input(@Positive long version,@PositiveOrZero long revision,@NotNull @Valid Details details,
                        @Size(max=80) String policy,@NotNull @Size(max=3) Set<@NotNull @Size(max=24) String> accepted,
                        @Size(max=64) String warningToken) {}
    public record Context(long revision,UUID round,UUID item,Details details,String policy,List<Commitment> terms,Long orderVersion, UUID permitItem,UUID referenceItem) {}
    private static UUID slot(UUID round,String kind) {
        return UUID.nameUUIDFromBytes((round+"/"+kind).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    public record Review(long revision,List<String> errors,List<String> warnings,String warningToken,
                         boolean advice,int unknown,boolean ready) {}

    private void lock(UUID id,long version) {
        // Uploads lock the round before checking the draft. Follow that order on review too.
        db.queryForList("""
            select r.id from order_file_rounds r join order_preflight p on p.round_id=r.id
            join order_drafts d on d.id=p.draft_id
            where p.draft_id=? and p.draft_version=? and d.user_id=? for update of r
            """,id,version,actor.getCurrentUserId());
        var rows=db.queryForList("""
            select version from order_drafts where id=? and user_id=? and status='ACTIVE' and expires_at>clock_timestamp()
             and schema_version=3 and body->>'step'='CHECKLISTS_READY'
             and (order_id is null or exists(select from order_submission_sources s join order_workflows w using(order_id)
                where s.order_id=order_drafts.order_id and s.draft_id=order_drafts.id and w.stage='SUBMITTED')) for update
            """,Long.class,id,actor.getCurrentUserId());
        if(rows.isEmpty()&&Boolean.TRUE.equals(db.queryForObject("select to_regclass('odms_pending_rework') is not null",Boolean.class)))
            rows=db.queryForList("""
                select d.version from order_drafts d join odms_pending_rework p on p.draft_id=d.id
                where d.id=? and d.user_id=? and d.schema_version=3 and d.body->>'step'='CHECKLISTS_READY'
                for update of d
                """,Long.class,id,actor.getCurrentUserId());
        if (rows.isEmpty()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        if (rows.getFirst()!=version) throw stale();
    }

    private Optional<Context> current(UUID id,long version) {
        return db.query("""
            select p.revision,p.round_id,p.item_id,p.details,o.version,
            (select count(*) from order_file_items i where i.round_id=p.round_id)
            from order_preflight p
            join order_drafts d on d.id=p.draft_id left join orders o on o.id=d.order_id
            where p.draft_id=? and p.draft_version=? for update of p
            """,(r,i)->new Context(r.getLong(1),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                JSON.readValue(r.getString(4),Details.class),POLICY,TERMS,r.getObject(5,Long.class),
                    r.getInt(6)==3?slot(r.getObject(2,UUID.class),"permit"):null,
                    r.getInt(6)>=2?slot(r.getObject(2,UUID.class),"reference"):null),id,version).stream().findFirst();
    }

    private String policy() { return json(Map.of("version",POLICY,"terms",TERMS)); }
    private static ApiException stale() { return new ApiException(ErrorCode.CONCURRENT_UPDATE); }

    @PostMapping("/open")
    @Transactional
    public ApiResponse<Context> open(@PathVariable UUID id,@RequestParam long version) {
        lock(id,version);
        var existing=current(id,version);
        if(existing.isPresent()) return ApiResponse.ok(existing.get());
        UUID round=UUID.randomUUID(),item=UUID.randomUUID();
        files.provision(round,"DRAFT",id,null,null,null,Map.of(item,false,slot(round,"reference"),false));
        db.update("""
            insert into order_preflight(draft_id,draft_version,round_id,item_id,policy,details)
            values(?,?,?,?,?::jsonb,coalesce((select details from order_preflight where draft_id=? and draft_version<?
             order by draft_version desc limit 1),'{"flexible":false,"recurring":false}'::jsonb))
            """,id,version,round,item,policy(),id,version);
        return ApiResponse.ok(current(id,version).orElseThrow());
    }

    static List<String> errors(Details d, LocalDate today,boolean attached,boolean pending) {
        List<String> errors=new ArrayList<>();
        if(d.fromDate==null || d.fromDate.isBefore(today)) errors.add("fromDate");
        if(d.startTime==null) errors.add("startTime");
        if(d.endTime==null || (d.startTime!=null && !d.endTime.isAfter(d.startTime))) errors.add("endTime");
        if(d.toDate==null || (d.fromDate!=null && d.toDate.isBefore(d.fromDate))) errors.add("toDate");
        if(d.flexible ? d.noticeHours==null || d.noticeHours<0 : d.noticeHours!=null) errors.add("noticeHours");
        if(d.contact==null || d.contact.isBlank()) errors.add("contact");
        if(d.phone==null || !d.phone.replaceAll("[ .()-]","").matches("\\+?[0-9]{8,15}")) errors.add("phone");
        if(d.access==null || !Set.of("OWNER","AUTHORIZED","UNKNOWN").contains(d.access)) errors.add("access");
        if(pending || ("AUTHORIZED".equals(d.access) && !attached)) errors.add("documents");
        // Pre-existing drafts may still contain only the original schedule/contact fields.
        var site=d.site;
        if(site!=null) {
            if(site.flightPurpose==null || !Set.of("SURVEY_MONITORING","AGRICULTURE","CONSTRUCTION_MONITORING",
                "INDUSTRIAL_INSPECTION","AREA_MONITORING","FOREST_MONITORING","OTHER").contains(site.flightPurpose)
                || site.purpose()==null || site.purpose().isBlank()) errors.add("flightPurpose");
            if(site.accessNotes==null || site.accessNotes.isBlank()) errors.add("accessNotes");
            if(site.relationship==null || site.relationship==MonitoringRelationship.OTHER &&
                (site.otherRelationship==null || site.otherRelationship.isBlank())) errors.add("relationship");
            if(!site.authorized) errors.add("authorized");
        }
        return errors;
    }

    @PostMapping("/preview")
    @Transactional
    public ApiResponse<Review> preview(@PathVariable UUID id,@RequestBody @Valid Input in) {
        lock(id,in.version);
        Context context=current(id,in.version).orElseThrow(OrderPreflight::stale);
        if(context.revision!=in.revision || !POLICY.equals(in.policy)) throw stale();
        return evaluate(id,in,context,drafts.prepareSnapshot(id,in.version,UUID.randomUUID()),null);
    }

    public record Checked(Context context,ChecklistDraftService.Prepared prepared) {}

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Checked recheck(UUID id,long version,long revision,UUID key) {
        lock(id,version);
        var context=current(id,version).orElseThrow(OrderPreflight::stale);
        if(context.revision()!=revision) throw stale();
        String proof=db.queryForObject("""
            select confirmation_hash from order_preflight where draft_id=? and draft_version=?
            """,String.class,id,version);
        if(proof==null) throw stale();
        var prepared=drafts.prepareSnapshot(id,version,key);
        evaluate(id,new Input(version,revision,context.details,POLICY,Set.of(),null),context,prepared,proof);
        return new Checked(context,prepared);
    }

    private ApiResponse<Review> evaluate(UUID id,Input in,Context context,ChecklistDraftService.Prepared prepared,String expected) {
        var body=prepared.scope();
        var origins=repository.origins(id);
        validator.validate(body,catalog.selection(),origins);
        var report=DraftGeometry.inspect(body,catalog.catalog(),origins,null,null,0);
        var region=areas.checkRegion(MonitoringAreaService.parse(body.area().coverageArea()));
        var attachments=files.list(new OrderFiles.Slot(context.round,context.item));
        var d=expected==null ? in.details.customerDetails() : in.details;
        var problems=errors(d,LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")),!attachments.isEmpty(),
                attachments.stream().anyMatch(f->!"READY".equals(f.state())));
        var allFiles=new ArrayList<>(attachments);
        // Earlier rounds can still contain customer attachments. Keep them in the review proof.
        if(context.permitItem!=null)
            allFiles.addAll(files.list(new OrderFiles.Slot(context.round,context.permitItem)));
        if(context.referenceItem!=null) {
            allFiles.addAll(files.list(new OrderFiles.Slot(context.round,context.referenceItem)));
            if(allFiles.stream().anyMatch(f->!"READY".equals(f.state())) && !problems.contains("documents"))
                problems.add("documents");
        }
        if(!region.errors().isEmpty()) problems.add("area");
        if(report.zones().stream().anyMatch(z->!"INSIDE".equals(z.status())) ||
           report.pairs().stream().anyMatch(p->"DENY".equals(p.decision()) ||
              "CONFIRM".equals(p.decision()) && body.reasons().getOrDefault(p.signature(),"").isBlank()))
            problems.add("objects");
        var document=JSON.valueToTree(prepared.document());
        var preview=document.path("preview");
        boolean advice=!preview.path("advice").isEmpty() || "UNKNOWN".equals(d.access);
        for(var request:document.path("checklistRequests"))
            if("REQUESTED".equals(request.path("adviceStatus").asString(""))) advice=true;
        if(!preview.path("blocking").isEmpty()) problems.add("checklists");
        var warnings=new ArrayList<String>();
        if(!preview.path("warnings").isEmpty()) warnings.add("CHECKLIST");
        if(!region.warnings().isEmpty()) warnings.add("REGION");
        if("UNKNOWN".equals(d.access)) warnings.add("ACCESS");
        if(d.fromDate!=null && d.toDate!=null && !d.toDate.isBefore(d.fromDate)
                && Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from orders where user_id=? and order_status not in ('CANCELLED','REJECTED')
                    and id is distinct from (select order_id from order_drafts where id=?)
                    and preferred_date_from<=? and coalesce(preferred_date_to,preferred_date_from)>=?
                    and ST_Intersects(target_area,ST_SetSRID(ST_GeomFromGeoJSON(?),4326)))
                """,Boolean.class,actor.getCurrentUserId(),id,d.toDate,d.fromDate,json(body.area().coverageArea()))))
            warnings.add("DUPLICATE");
        var token=digest(List.of(id,in.version,d,POLICY,warnings,allFiles,preview.path("warnings"),region.warnings()));
        if(expected!=null) {
            if(!problems.isEmpty() || !digest(List.of(token,TERMS)).equals(expected)) throw stale();
            return ApiResponse.ok(new Review(in.revision,List.of(),warnings,token,advice,0,true));
        }
        if(!warnings.isEmpty() && !token.equals(in.warningToken)) problems.add("warnings");
        for(var term:TERMS) if(!in.accepted.contains(term.code)) problems.add(term.code);
        String proof=problems.isEmpty()?digest(List.of(token,TERMS)):null;
        db.update("""
            update order_preflight set revision=revision+1,details=?::jsonb,policy=?::jsonb,warnings=?::jsonb,
            confirmation_hash=?,confirmed_at=case when cast(? as text) is null then null else now() end,reviewed_at=now()
            where draft_id=? and draft_version=?
            """,json(d),policy(),json(warnings),proof,proof,id,in.version);
        int unknown=body.objects().stream().mapToInt(o->(int)o.answers().values().stream().filter(OrderDraft.Answer::unknown).count()).sum();
        return ApiResponse.ok(new Review(in.revision+1,problems,warnings,token,advice,unknown,problems.isEmpty()));
    }
}
