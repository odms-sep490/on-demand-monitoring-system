package com.ondemandmonitoring.order.files;

import com.ondemandmonitoring.media.service.StorageLayout;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.order.workflow.WorkflowFeatures;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.io.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.ondemandmonitoring.order.files.OrderFileContent.PART;

@Service
@ConditionalOnProperty(name={"odms.order-v2.enabled","odms.order-v2.files-enabled"},havingValue="true")
public class OrderFiles implements ObjectCleanupGuard {
    public record Metadata(String filename,String mime,int size,String sha256) {}
    public record Receipt(UUID id,Metadata metadata,String state,List<Integer> parts) {}
    public record Download(Metadata metadata,byte[] bytes) {}
    public record Slot(UUID round,UUID item) {}
    private record Claim(Receipt receipt,UUID lease) {}
    private final JdbcTemplate db;
    private final AuthenticatedUserResolver users;
    private final IMediaObjectStorage storage;
    private final ObjectCleanupOutbox cleanup;
    private final TransactionTemplate tx;
    private final WorkflowFeatures features;
    private final Semaphore workers = new Semaphore(2);

    public OrderFiles(JdbcTemplate db, AuthenticatedUserResolver users, IMediaObjectStorage storage,
                      ObjectCleanupOutbox cleanup, PlatformTransactionManager manager, WorkflowFeatures features) {
        this.features=features;
        this.db=db;
        this.users=users;
        this.storage=storage;
        this.cleanup=cleanup;
        this.tx=new TransactionTemplate(manager);
    }

    // Only business handlers provision the authorized attachment slots.
    public void provision(UUID round,String kind,UUID draft,String order,UUID scope,UUID request,Map<UUID,Boolean> items) {
        if (!features.filesEnabled(kind) || items.isEmpty()) throw invalid();
        tx.executeWithoutResult(t->{
            db.update("insert into order_file_rounds(id,kind,draft_id,order_id,scope_id,request_id) values(?,?,?,?,?,?)",
                    round,kind,draft,order,scope,request);
            items.forEach((id,required)->db.update("insert into order_file_items(round_id,item_id,required) values(?,?,?)",
                    round,id,required));
        });
    }

    public void seal(UUID round) {
        tx.executeWithoutResult(t->{
            authorize(new Slot(round,null),true);
            if (db.queryForObject("select odms_files_ready(?)",Boolean.class,round)!=Boolean.TRUE) throw invalid();
            db.update("update order_file_rounds set sealed_at=now() where id=?",round);
        });
    }

    private String authorize(Slot s,boolean write) {
        var user=users.getCurrentUser();
        String actor=user.getId(), role=user.getRole().getCode().name();
        var rows=db.queryForList("""
            select * from order_file_rounds r where id=? and
             (cast(? as uuid) is null or exists(select from order_file_items where round_id=r.id and item_id=?))
             for update
            """,s.round,s.item,s.item);
        if (rows.isEmpty()) throw denied();
        var r=rows.getFirst();
        boolean sealed=r.get("sealed_at")!=null;
        if ((sealed && write) || !features.filesEnabled((String)r.get("kind"))) throw denied();
        boolean allowed=switch ((String)r.get("kind")) {
            case "CONFIRMATION" -> !db.queryForList("""
                select 1 from order_offline_confirmations c
                join odms_live_offline_offers v on (v.offer_id,v.version,v.manager_id,v.customer_id)=
                  (c.offer_id,c.offer_version,c.manager_id,c.customer_id)
                join users u on u.id=? and u.is_active join roles a on a.role_id=u.role_id and a.is_active and a.code=?
                where c.round_id=? and v.order_id=? and v.scope_id=?
                  and not exists(select from order_scan_reviews where round_id=c.round_id)
                  and ((a.code='MANAGER' and c.manager_id=u.id) or
                    (a.code='ADMIN' and ? and u.id not in(c.manager_id,c.customer_id)
                      and exists(select from order_signed_scans where round_id=c.round_id)))
                """,actor,role,s.round,r.get("order_id"),r.get("scope_id"),sealed&&!write).isEmpty();
            case "DRAFT" -> sealed ? canReadSubmission(s.round,actor,role) :
                role.equals("CUSTOMER") && !db.queryForList("""
                    select id from order_drafts where id=? and user_id=? and status='ACTIVE' and expires_at>now() for share
                    """,r.get("draft_id"),actor).isEmpty();
            case "SURVEY" -> role.equals("MANAGER") && !db.queryForList("""
                select w.order_id from order_workflows w join order_scope_heads h using(order_id)
                where w.order_id=? and w.manager_id=? and (? or (h.current_id=? and (w.stage='SURVEY' or
                  (w.stage='SCOPE_PREPARATION' and exists(select from order_survey_report_documents d
                    where d.id=? and d.previous_id is not null and d.revision_id is null))))) for share
                """,r.get("order_id"),actor,sealed,r.get("scope_id"),s.round).isEmpty();
            case "SUPPLEMENT" -> (!sealed && s.round.equals(r.get("request_id"))) ?
                features.fieldRequests() && role.equals("CUSTOMER") && !db.queryForList("""
                  select w.order_id from order_workflows w join orders o on o.id=w.order_id
                  join order_scope_heads h on h.order_id=w.order_id
                  join order_supplement_fields f on f.scope_id=h.current_id and f.order_id=w.order_id
                  where w.order_id=? and o.user_id=? and f.id=? and f.state='OPEN' and f.response_type='DOCUMENT'
                  and w.request_id=f.round_id and w.request_kind='INFORMATION' for share of w,f
                  """,r.get("order_id"),actor,s.round).isEmpty()
                : !db.queryForList("""
                select w.order_id from order_workflows w join order_scope_heads h using(order_id)
                join orders o on o.id=w.order_id where w.order_id=? and (
                (? and ?='MANAGER' and w.manager_id=?) or
                (?='CUSTOMER' and o.user_id=? and (? or (w.stage='WAITING_CUSTOMER_RESPONSE'
                 and w.request_kind='INFORMATION' and w.request_id=? and h.current_id=?)))) for share
                """,r.get("order_id"),sealed,role,actor,role,actor,sealed,r.get("request_id"),r.get("scope_id")).isEmpty();
            default -> false;
        };
        if (!allowed) throw denied();
        return actor;
    }

    private boolean canReadSubmission(UUID round,String actor,String role) {
        return !db.queryForList("""
            select o.id from order_submission_receipts r join order_preflight p using(draft_id,draft_version)
            join orders o on o.id=r.order_id join order_workflows w on w.order_id=o.id
            where p.round_id=? and ((?='CUSTOMER' and o.user_id=?) or (?='MANAGER' and w.manager_id=?))
            """,round,role,actor,role,actor).isEmpty();
    }

    private List<Receipt> receipts(Slot s,UUID id) {
        return db.query("""
            select f.*,array(select part from order_file_chunks where file_id=f.id order by part) as parts
            from order_file_links l join order_files f on f.id=l.file_id
            where l.round_id=? and l.item_id=? and (cast(? as uuid) is null or f.id=?) order by f.filename,f.id
            """,(rs,i)->new Receipt(rs.getObject("id",UUID.class),
                new Metadata(rs.getString("filename"),rs.getString("mime"),rs.getInt("size_bytes"),rs.getString("sha256")),
                rs.getString("state"),List.of((Integer[])rs.getArray("parts").getArray())),s.round,s.item,id,id);
    }

    public List<Receipt> list(Slot s) {
        return tx.execute(t->{ authorize(s,false); return receipts(s,null); });
    }

    private Receipt receipt(Slot s,UUID id) {
        return receipts(s,id).stream().findFirst().orElseThrow(OrderFiles::denied);
    }

    public Receipt start(Slot s,Metadata m) {
        OrderFileContent.check(m);
        return tx.execute(t->{
            String actor=authorize(s,true);
            var linked=receipts(s,null);
            if(Boolean.TRUE.equals(db.queryForObject("select kind='CONFIRMATION' from order_file_rounds where id=?",Boolean.class,s.round))
                && (!"application/pdf".equals(m.mime) || linked.stream().anyMatch(f->!f.metadata.sha256.equals(m.sha256)))) throw invalid();
            var ids=db.queryForList("select id from order_files where round_id=? and uploader_id=? and sha256=?",
                    UUID.class,s.round,actor,m.sha256);
            UUID id=ids.isEmpty()?UUID.randomUUID():ids.getFirst();
            if (linked.stream().noneMatch(f->id.equals(f.id)) && linked.size()>=10) throw invalid();
            if (ids.isEmpty()) {
                if (db.queryForObject("select coalesce(sum(size_bytes),0) from order_files where round_id=?",
                        Long.class,s.round)+m.size>100L*OrderFileContent.MIB) throw invalid();
                db.update("""
                    insert into order_files(id,round_id,uploader_id,filename,mime,size_bytes,sha256)
                    values(?,?,?,?,?,?,?)
                    """,id,s.round,actor,m.filename,m.mime,m.size,m.sha256);
            }
            db.update("insert into order_file_links(round_id,item_id,file_id) values(?,?,?) on conflict do nothing",
                    s.round,s.item,id);
            var result=receipt(s,id);
            if (!result.metadata.mime.equals(m.mime) || result.metadata.size!=m.size) throw invalid();
            return result;
        });
    }

    public void part(Slot s,UUID id,int index,byte[] bytes) {
        tx.executeWithoutResult(t->{
            authorize(s,true);
            var file=receipt(s,id);
            if (!file.state.equals("UPLOADING") || index<0 || index>=40 || bytes.length==0
                    || bytes.length!=Math.min(PART,file.metadata.size-index*PART)) throw invalid();
            if (db.update("""
                insert into order_file_chunks(file_id,part,content) values(?,?,?) on conflict do nothing
                """,id,index,bytes)==0 && !Arrays.equals(bytes,db.queryForObject(
                    "select content from order_file_chunks where file_id=? and part=?",byte[].class,id,index))) throw invalid();
            db.update("update order_files set expires_at=now()+interval '24 hours' where id=?",id);
        });
    }

    private Claim claim(Slot s,UUID id) {
        authorize(s,true);
        var file=receipt(s,id);
        if (file.state.equals("READY")) return new Claim(file,null);
        if (file.parts.size()!=(file.metadata.size+PART-1)/PART) throw invalid();
        var lease=UUID.randomUUID();
        if (db.update("""
            update order_files set state='VERIFYING',lease_id=?,lease_until=now()+interval '5 minutes'
            where id=? and (lease_until is null or lease_until<now())
            """,lease,id)==0) throw busy();
        return new Claim(file,lease);
    }

    public Receipt complete(Slot s,UUID id) {
        if (!workers.tryAcquire()) throw busy();
        try {
            var claim=tx.execute(t->claim(s,id));
            if (claim.lease==null) return claim.receipt;
            try {
                return store(s,id,claim.lease,claim.receipt.metadata);
            } catch (RuntimeException e) {
                db.update("update order_files set state='UPLOADING',lease_id=null,lease_until=null where id=? and lease_id=?",
                        id,claim.lease);
                throw e;
            }
        } finally {
            workers.release();
        }
    }

    private Receipt store(Slot s,UUID id,UUID lease,Metadata m) {
        byte[] bytes=db.queryForObject("select string_agg(content,''::bytea order by part) from order_file_chunks where file_id=?",
                byte[].class,id);
        OrderFileContent.verify(m,bytes);
        String bucket=storage.bucket(),key=base(id)+lease;
        String reservation=cleanup.reserveUpload(bucket,key,type(),id.toString());
        var stored=storage.put(key,m.mime,m.size,new ByteArrayInputStream(bytes),"Order file");
        if (!bucket.equals(stored.bucket()) || !key.equals(stored.key())) throw invalid();
        return tx.execute(t->{
            authorize(s,true);
            receipt(s,id);
            cleanup.protectReservation(reservation);
            if (db.update("""
                update order_files set state='READY',bucket=?,object_key=?,expires_at=null,lease_id=null,lease_until=null
                where id=? and lease_id=?
                """,bucket,key,id,lease)!=1) throw busy();
            db.update("delete from order_file_chunks where file_id=?",id);
            cleanup.cancelReservation(reservation);
            return receipt(s,id);
        });
    }

    public Download download(Slot s,UUID id) throws IOException {
        var location=tx.execute(t->{
            authorize(s,false);
            var f=receipt(s,id);
            if (!f.state.equals("READY")) throw invalid();
            return db.queryForMap("select bucket,object_key,filename,mime,size_bytes,sha256 from order_files where id=?",id);
        });
        return read(location);
    }

    public Download publishedSurvey(String order, UUID report, UUID file) throws IOException {
        var user=users.getCurrentUser();
        if(!features.filesEnabled("SURVEY") || !"CUSTOMER".equals(user.getRole().getCode().name()))throw denied();
        var rows=db.queryForList("""
            select distinct f.bucket,f.object_key,f.filename,f.mime,f.size_bytes,f.sha256 from order_files f
            join order_survey_finding_files l on l.file_id=f.id
            join order_survey_findings s on s.report_id=l.report_id and s.finding_id=l.finding_id
            join order_survey_report_documents d on d.revision_id=l.report_id
            join order_survey_report_revisions r on r.id=d.revision_id
            join order_feasibility_reviews a on a.id=d.case_id
            join orders o on o.id=a.order_id join users u on u.id=o.user_id
            join order_scope_heads h on h.order_id=o.id and h.current_id=a.scope_id
            where u.is_active and u.id=? and o.id=? and r.id=? and f.id=? and d.published and s.shared
              and f.state='READY' and r.revoked_at is null
            """,user.getId(),order,report,file);
        if(rows.size()!=1)throw denied();
        return read(rows.getFirst());
    }

    private Download read(Map<String,Object> location) throws IOException {
        var m=new Metadata((String)location.get("filename"),(String)location.get("mime"),
                (Integer)location.get("size_bytes"),(String)location.get("sha256"));
        try (var input=storage.open((String)location.get("bucket"),(String)location.get("object_key")).inputStream()) {
            var data=input.readNBytes(m.size+1);
            if (data.length!=m.size) throw invalid();
            return new Download(m,data);
        }
    }

    public void remove(Slot s,UUID id) {
        tx.executeWithoutResult(t->{
            authorize(s,true);
            receipt(s,id);
            db.update("delete from order_file_links where round_id=? and item_id=? and file_id=?",s.round,s.item,id);
            var deleted=db.queryForList("""
                delete from order_files where id=? and not exists(select from order_file_links where file_id=?)
                returning bucket,object_key
                """,id,id);
            if (!deleted.isEmpty() && deleted.getFirst().get("bucket")!=null)
                cleanup.enqueue((String)deleted.getFirst().get("bucket"),(String)deleted.getFirst().get("object_key"),type(),id.toString());
        });
    }

    @Scheduled(cron="0 25 3 * * *",zone="Asia/Ho_Chi_Minh")
    public void expire() {
        if (!features.retentionEnabled()) return;
        db.update("""
            with batch as (
                select f.id,p.revision from odms_order_expiry_candidates c
                join order_files f on f.id=c.id join order_file_rounds r on r.id=f.round_id
                cross join odms_lifecycle_policy p
                where p.retention and r.sealed_at is null and f.bucket is null and f.object_key is null
                 and f.state<>'READY' and f.expires_at<now() and (f.lease_until is null or f.lease_until<now())
                order by f.expires_at,f.id limit 25 for update of r,f skip locked
            ), purged as (
                delete from order_files f using batch b where f.id=b.id returning f.id,b.revision
            )
            insert into order_lifecycle_audit(action,target,revision) select 'UPLOAD_EXPIRY',id::text,revision from purged
            """);
    }

    private String base(UUID id) {
        return StorageLayout.of(storage).files().write()+id+"/";
    }

    public String type() { return "ORDER_FILE"; }

    public Decision inspect(String bucket,String key,String ownerId) {
        try {
            UUID id=UUID.fromString(ownerId);
            String root = StorageLayout.of(storage).files().baseOf(key);
            if (root == null) return Decision.DEFER;
            String prefix = root + id + "/";
            if (!storage.bucket().equals(bucket) || !key.startsWith(prefix)) return Decision.DEFER;
            UUID lease=UUID.fromString(key.substring(prefix.length()));
            if (!key.equals(prefix+lease)) return Decision.DEFER;
            if (!db.queryForList("select id from order_files where bucket=? and object_key=?",bucket,key).isEmpty())
                return Decision.REFERENCED;
            return db.queryForList("select id from order_files where id=? and lease_id=? and lease_until>=now()",id,lease)
                    .isEmpty()?Decision.DELETE:Decision.DEFER;
        } catch (IllegalArgumentException e) {
            return Decision.DEFER;
        }
    }

    private static ApiException denied() { return new ApiException(ErrorCode.ACCESS_DENIED); }
    private static ApiException busy() { return new ApiException(ErrorCode.CONCURRENT_UPDATE); }
    private static ApiException invalid() { return new ApiException(ErrorCode.INVALID_REQUEST); }
}
