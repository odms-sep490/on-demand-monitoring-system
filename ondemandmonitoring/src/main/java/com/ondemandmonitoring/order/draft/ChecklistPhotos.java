package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.media.service.StorageLayout;

import static com.ondemandmonitoring.order.draft.DraftGeometry.require;
import static com.ondemandmonitoring.order.objectservice.ChecklistContract.LIMITS;

import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import com.ondemandmonitoring.order.objectservice.ChecklistPois.Poi;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Request;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

final class ChecklistPhotos {
  private ChecklistPhotos() {}

  enum Purpose { IDENTITY, ISSUE, EXPECTED, BEFORE, OTHER }
  enum Kind { PIN, BOX, ARROW, NOTE }
  record Mark(@NotNull Kind kind, @NotNull Double x, @NotNull Double y,
              Double x2, Double y2, @Size(max=500) String note) {}
  record Link(@NotNull UUID objectId, UUID applicationId, @Size(max=20) String code,
              UUID poiId, UUID requestId, @NotNull Purpose purpose) {}
  record Photo(@NotNull UUID fileId, @NotEmpty @Size(max=250) List<@NotNull @Valid Link> links,
               @NotNull @Size(max=10) List<@NotNull @Valid Mark> marks) {}
  record Usage(Set<UUID> files, Map<ChecklistPreview.Task,Set<UUID>> tasks) {}

  private static boolean unit(Double n) { return n!=null && n>=0 && n<=1; }

  static void validateMark(Mark m) {
    boolean pair=m.kind()==Kind.BOX || m.kind()==Kind.ARROW;
    require(unit(m.x()) && unit(m.y()) && (pair
        ? unit(m.x2()) && unit(m.y2()) && (!m.x().equals(m.x2()) || !m.y().equals(m.y2()))
          && (m.kind()!=Kind.BOX || !m.x().equals(m.x2()) && !m.y().equals(m.y2()))
        : m.x2()==null && m.y2()==null)
        && (m.kind()!=Kind.NOTE || m.note()!=null && !m.note().isBlank()),"Chú thích không hợp lệ.");
  }

  static Usage validate(UUID id, OrderDraft.Body body, List<Poi> pois, List<Request> requests,
      ChecklistPreview.Result result, List<Photo> photos, Set<String> warnings,
      DraftReferenceRepository repo, IMediaObjectStorage storage, ObjectCatalogService catalog, UUID point) {
    var usage=new HashMap<UUID,Set<UUID>>();
    for(var o:body.objects()) usage.put(o.id(),new HashSet<>(o.referenceIds()));
    for(var a:body.serviceApplications()) {
      var ids=usage.get(a.objectId());
      ids.addAll(a.referenceIds());
      for(var r:body.customServiceRequests()) if(r.requestId().equals(a.customRequestId())) ids.addAll(r.referenceIds());
    }
    if(photos.isEmpty() && usage.values().stream().allMatch(Set::isEmpty))
      return new Usage(Set.of(),Map.of());
    var files=new HashMap<UUID,DraftReferenceRepository.File>();
    for(var f:repo.checklistFiles(id,point,false)) files.put(f.id(),f);
    var tasks=new HashMap<ChecklistPreview.Task,Set<UUID>>();
    var pointFiles=new HashMap<UUID,Set<UUID>>();
    var requestFiles=new HashMap<UUID,Set<UUID>>();
    var seen=new HashSet<UUID>();
    for(var photo:photos) {
      var file=files.get(photo.fileId());
      require(file!=null && seen.add(file.id()),"Ảnh không thuộc nháp hoặc đã hết hạn.");
      photo.marks().forEach(ChecklistPhotos::validateMark);
      if(photo.marks().size()>=LIMITS.annotationsPerImage().warning()) warnings.add("ANNOTATIONS_WARNING");
      var destinations=new HashSet<List<?>>();
      for(var l:photo.links()) {
        var ids=usage.get(l.objectId());
        require(ids!=null && (file.object().equals(l.objectId()) || ids.contains(file.id())),
            "Ảnh không thuộc đối tượng.");
        ids.add(file.id());
        require((l.poiId()!=null?1:0)+(l.requestId()!=null?1:0)+(l.applicationId()!=null?1:0)==1
            && (l.applicationId()!=null)==(l.code()!=null)
            && destinations.add(Arrays.asList(l.objectId(),l.applicationId(),l.code(),l.poiId(),l.requestId())),
            "Liên kết ảnh không hợp lệ.");
        if(l.poiId()!=null) {
          require(pois.stream().anyMatch(p->p.id().equals(l.poiId()) && p.objectId().equals(l.objectId())),
              "Cần gỡ ảnh trước khi xóa vị trí.");
          pointFiles.computeIfAbsent(l.poiId(),k->new HashSet<>()).add(file.id());
        } else if(l.requestId()!=null) {
          require(requests.stream().anyMatch(r->r.requestId().equals(l.requestId()) &&
              r.targets().stream().anyMatch(t->l.objectId().equals(t.objectId()))),
              "Cần gỡ ảnh trước khi xóa yêu cầu.");
          requestFiles.computeIfAbsent(l.requestId(),k->new HashSet<>()).add(file.id());
        } else {
          var task=result.tasks().stream().filter(t->t.objectId().equals(l.objectId()) && t.code().equals(l.code())
              && t.sources().stream().anyMatch(s->s.applicationId().equals(l.applicationId()))).findFirst();
          require(task.isPresent(),"Không tìm thấy công việc của ảnh.");
          tasks.computeIfAbsent(task.get(),k->new TreeSet<>()).add(file.id());
        }
      }
    }
    for(var ids:tasks.values()) {
      require(ids.size()<=LIMITS.referencesPerItem().max(),"Tối đa 3 ảnh mỗi công việc.");
      if(ids.size()>=LIMITS.referencesPerItem().warning()) warnings.add("REFERENCES_WARNING");
    }
    for(var ids:pointFiles.values()) {
      require(ids.size()<=LIMITS.referencesPerPoint().max(),"Tối đa 3 ảnh mỗi vị trí.");
      if(ids.size()>=LIMITS.referencesPerPoint().warning()) warnings.add("REFERENCES_WARNING");
    }
    for(var ids:requestFiles.values()) require(ids.size()<=LIMITS.referencesPerRequest(),"Tối đa 3 ảnh mỗi yêu cầu.");
    var limits=catalog.selection().settings();
    int perObject=Math.min(limits.photosPerObject(),LIMITS.referencesPerObject());
    int maxOrderPhotos=Math.max(perObject,body.objects().size()*perObject);
    long maxPhotoBytes=Math.min((long) limits.photoMb()*DraftReferenceRepository.MB,LIMITS.referenceBytes());
    long maxOrderBytes=(long) maxOrderPhotos*maxPhotoBytes;
    var distinct=new TreeSet<UUID>();
    for(var ids:usage.values()) {
      require(ids.size()<=perObject,"Quá nhiều ảnh cho đối tượng.");
      distinct.addAll(ids);
    }
    long total=0;
    for(var fid:distinct) {
      var f=files.get(fid);
      require(f!=null && f.bucket().equals(storage.bucket()) &&
          (StorageLayout.of(storage).drafts() + DraftReferenceRepository.suffix(id,f.object(),fid)).equals(f.key())
          && f.size()<=maxPhotoBytes,
          "Ảnh tham khảo không hợp lệ.");
      total+=f.size();
    }
    require(distinct.size()<=maxOrderPhotos && total<=maxOrderBytes,
        "Vượt hạn mức ảnh của đơn.");
    return new Usage(distinct,tasks);
  }
}
