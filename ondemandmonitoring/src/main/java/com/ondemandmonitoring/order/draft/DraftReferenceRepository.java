package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.media.service.StorageLayout;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.catalog.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class DraftReferenceRepository {
  @org.springframework.beans.factory.annotation.Value("${odms.object-services.draft-enabled:false}")
  private boolean writeV2;
  @org.springframework.beans.factory.annotation.Value("${odms.object-checklists.draft-enabled:false}")
  private boolean writeV3;
  private final JdbcTemplate db;
  private final OrderDraftRepository drafts;
  private final AuthenticatedUserResolver actor;
  private final ObjectCatalogService catalog;
  static final int MB = 1024 * 1024;

  record File(
      UUID id,
      UUID object,
      String bucket,
      String key,
      int size,
      String status,
      String hash,
      UUID request) {}

  List<File> files(UUID id, String condition, Object... args) {
    var params = new ArrayList<Object>();
    params.add(id);
    params.addAll(Arrays.asList(args));
    return db.query(
        "select * from order_draft_references where draft_id=? and " + condition,
        (r, i) ->
            new File(
                r.getObject("file_id", UUID.class),
                r.getObject("object_id", UUID.class),
                r.getString("bucket"),
                r.getString("object_key"),
                r.getInt("size_bytes"),
                r.getString("status"),
                r.getString("sha256"),
                r.getObject("request_id", UUID.class)),
        params.toArray());
  }

  static String key(String prefix, UUID draft, UUID object, UUID file) {
    return StorageLayout.DEFAULT.drafts() + suffix(draft, object, file);
  }

  static String suffix(UUID draft, UUID object, UUID file) {
    return draft
        + "/objects/"
        + object
        + "/references/"
        + file
        + ".jpg";
  }

  @Transactional
  public File reserve(
      UUID id, UUID object, UUID request, String bucket, String prefix, DraftPhoto photo) {
    return reserve(id, object, request, bucket, StorageLayout.DEFAULT, photo);
  }

  @Transactional
  public File reserve(
      UUID id, UUID object, UUID request, String bucket, StorageLayout layout, DraftPhoto photo) {
    var owner = actor.getCurrentUserId();
    var rows=db.queryForList("""
        select schema_version from order_drafts where id=? and user_id=? and status='ACTIVE'
        and expires_at>clock_timestamp() for update
        """,Integer.class,id,owner);
    if(rows.isEmpty()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
    boolean v3=rows.getFirst()==3;
    var draft = v3 ? null : drafts.get(owner, id);
    if(v3) {
      drafts.requireReadable(owner,id);
      require(writeV2 && writeV3 && Boolean.TRUE.equals(db.queryForObject("""
          select exists(select from order_drafts d, jsonb_array_elements(d.body->'objects') o
          where d.id=? and o->>'id'=? and (select allow_photos from order_service_settings where singleton))
          """,Boolean.class,id,object.toString())), "Không thể tải ảnh cho đối tượng này.");
    } else {
      require(
        (!draft.body().v2() || writeV2) && (draft.body().step() == OrderDraft.Step.OBJECTS
            || (draft.body().v2() && draft.body().step()==OrderDraft.Step.SERVICES
              && Boolean.TRUE.equals(db.queryForObject(
                  "select allow_photos from order_service_settings where singleton",Boolean.class))))
            && draft.body().objects().stream().anyMatch(x -> x.id().equals(object)),
        "Chọn đối tượng đã lưu trước khi tải ảnh.");
    }
    var limits = catalog.selection().settings();
    // Release abandoned reservations without reusing their storage keys.
    db.update(
        "update order_draft_references set status='DETACHED',request_id=gen_random_uuid() where"
            + " draft_id=? and status='PENDING' and changed_at<now()-interval '15 minutes'",
        id);
    var active = files(id, "status <> 'DETACHED' for update");
    for (var f : active)
      if (f.object.equals(object) && f.request.equals(request)) {
        require(
            f.hash.equals(photo.hash())
                && Set.of("UPLOADED", "LINKED").contains(f.status)
                && f.bucket.equals(bucket)
                && (layout.drafts() + suffix(id, object, f.id)).equals(f.key),
            "Yêu cầu tải ảnh đang xử lý hoặc đã hết hiệu lực.");
        return f;
      }
    require(
        active.stream().filter(f -> f.status.equals("PENDING")).count() < 3,
        "Chỉ được tải đồng thời 3 ảnh.");
    var used = new HashSet<UUID>();
    if(!v3) draft.body().objects().stream().filter(x -> x.id().equals(object))
        .forEach(x -> used.addAll(x.referenceIds()));
    if (!v3 && draft.body().v2()) used.addAll(db.queryForList(
        "select file_id from order_draft_service_files where draft_id=? and object_id=?",
        UUID.class,id,object));
    active.stream().filter(f -> f.object.equals(object) && !f.status.equals("LINKED"))
        .forEach(f -> used.add(f.id));
    int objectCount =
        v3
            ? Math.max(
                1,
                Optional.ofNullable(
                        db.queryForObject(
                            "select jsonb_array_length(body->'objects') from order_drafts where id=?",
                            Integer.class,
                            id))
                    .orElse(1))
            : Math.max(1, draft.body().objects().size());
    int perObject = v3 ? Math.min(5, limits.photosPerObject()) : limits.photosPerObject();
    long maxOrderPhotos = (long) objectCount * perObject;
    int photoMb = v3 ? Math.min(10, limits.photoMb()) : limits.photoMb();
    long maxOrderBytes = maxOrderPhotos * photoMb * MB;
    // V3 may stage one replacement before unlinking the previous photo atomically.
    require(
        v3
            ? active.size() < maxOrderPhotos + 1 && used.size() < perObject
            : active.size() < maxOrderPhotos && used.size() < perObject,
        "Đã đạt giới hạn số ảnh tham khảo.");
    require(
        photo.bytes().length <= photoMb * MB
            && active.stream().mapToLong(File::size).sum() + photo.bytes().length
                <= (v3 ? maxOrderBytes + (long) photoMb * MB : maxOrderBytes),
        "Vượt dung lượng ảnh tham khảo.");
    var file = UUID.randomUUID();
    var key = layout.drafts() + suffix(id, object, file);
    db.update(
        "insert into"
            + " order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,size_bytes,width,height,sha256,status)"
            + " values(?,?,?,?,?,?,?,?,?,?,'PENDING')",
        file,
        id,
        object,
        request,
        bucket,
        key,
        photo.bytes().length,
        photo.width(),
        photo.height(),
        photo.hash());
    return new File(
        file, object, bucket, key, photo.bytes().length, "PENDING", photo.hash(), request);
  }

  public void finish(UUID file, boolean success) {
    int n =
        db.update(
            "update order_draft_references set status=?,changed_at=now(),request_id=case when ?"
                + " then request_id else gen_random_uuid() end where file_id=? and"
                + " status='PENDING'",
            success ? "UPLOADED" : "DETACHED",
            success,
            file);
    if (success && n != 1) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
  }

  // The draft version update holds the parent lock until both JSON and links commit.
  void sync(UUID draft, OrderDraft.Body body, ObjectCatalog.Limits limits) {
    checkFiles(draft,body,limits,true);
  }

  private record Link(UUID object,String type,UUID scope,UUID file) {}

  void checkFiles(UUID draft, OrderDraft.Body body, ObjectCatalog.Limits limits, boolean write) {
    var byId = new HashMap<UUID, File>();
    for (var f : files(draft, "status in ('LINKED','UPLOADED')" + (write?" for update":""))) byId.put(f.id, f);
    Map<UUID,Set<UUID>> usage = new HashMap<>();
    Set<Link> links = new HashSet<>();
    for (var item : body.objects()) {
      var ids = new HashSet<>(item.referenceIds());
      require(ids.size()==item.referenceIds().size(),"Ảnh trùng lặp.");
      usage.put(item.id(),ids);
      for (UUID id : item.referenceIds()) {
        var f = byId.get(id);
        require(
            f != null && f.object.equals(item.id()), "Ảnh không thuộc đối tượng hoặc đã hết hạn.");
      }
    }
    if (body.v2()) {
      Map<UUID,List<UUID>> shared = new HashMap<>();
      for (var r : body.customServiceRequests()) {
        require(r.referenceIds().size()<=3,"Tối đa 3 ảnh chung.");
        shared.put(r.requestId(),r.referenceIds());
      }
      for (var a : body.serviceApplications()) {
        for (var file : a.referenceIds())
          require(links.add(new Link(a.objectId(),"APPLICATION",a.applicationId(),file)),"Ảnh trùng lặp.");
        for (var file : shared.getOrDefault(a.customRequestId(),List.of()))
          require(links.add(new Link(a.objectId(),"REQUEST",a.customRequestId(),file)),"Ảnh trùng lặp.");
      }
      for (var link : links) {
        require(usage.containsKey(link.object()) && byId.containsKey(link.file()),"Ảnh không thuộc bản nháp.");
        usage.get(link.object()).add(link.file());
      }
    }
    int perObject = limits.photosPerObject();
    int maxOrderPhotos = Math.max(perObject, body.objects().size() * perObject);
    long maxOrderBytes = (long) maxOrderPhotos * limits.photoMb() * MB;
    Set<UUID> selected = new HashSet<>();
    for (var ids : usage.values()) {
      require(ids.size()<=perObject,"Quá nhiều ảnh cho đối tượng.");
      selected.addAll(ids);
    }
    long bytes = selected.stream().map(byId::get).mapToLong(File::size).sum();
    require(
        selected.size() <= maxOrderPhotos && bytes <= maxOrderBytes,
        "Vượt hạn mức ảnh của đơn.");
    if (!write) return;
    if (body.v2()) {
      db.update("delete from order_draft_service_files where draft_id=?",draft);
      if (!links.isEmpty()) db.batchUpdate("""
          insert into order_draft_service_files(draft_id,file_id,object_id,scope_type,scope_id)
          values(?,?,?,?,?)
          """,links.stream().map(l -> new Object[]{draft,l.file(),l.object(),l.type(),l.scope()}).toList());
    }
    for (var id : selected) if (!byId.remove(id).status.equals("LINKED")) transition(id,"LINKED");
    for (var f : byId.values()) if (f.status.equals("LINKED")) transition(f.id, "DETACHED");
  }

  // Pin the previous revision before calling this under the draft lock.
  List<File> checklistFiles(UUID draft, UUID point, boolean lock) {
    return files(draft,"(status in ('UPLOADED','LINKED') or (status='DETACHED' and file_id in "
        +"(select file_id from order_draft_recovery_files where draft_id=? and point_id=?)))"
        +(lock?" for update":""),draft,point);
  }

  void syncChecklist(UUID draft, Set<UUID> selected, UUID point) {
    var remaining=new HashSet<>(selected);
    for(var f:checklistFiles(draft,point,true)) {
      if(remaining.remove(f.id())) {
        if(!f.status().equals("LINKED")) transition(f.id(),"LINKED");
      } else if(f.status().equals("LINKED")) transition(f.id(),"DETACHED");
    }
    require(remaining.isEmpty(),"Ảnh đã hết hạn. Vui lòng tải lại.");
  }

  private void transition(UUID file, String status) {
    db.update(
        "update order_draft_references set status=?,changed_at=now(),request_id=case when"
            + " status='LINKED' then gen_random_uuid() else request_id end where file_id=?",
        status,
        file);
  }
}
