package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.media.service.StorageLayout;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.order.catalog.ObjectCatalogService;
import java.io.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/order-drafts/{id}/references")
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
@PreAuthorize("hasRole('CUSTOMER')")
public class DraftReferenceController {
  private final OrderDraftService drafts;
  private final ObjectCatalogService catalog;
  private final DraftReferenceRepository references;
  private final IMediaObjectStorage storage;
  private static final String JPEG = "image/jpeg";

  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<UUID> upload(
      @PathVariable UUID id,
      @RequestParam UUID objectId,
      @RequestParam UUID requestId,
      @RequestPart MultipartFile file) {
    drafts.requireReadable(id);
    var photo = DraftPhoto.read(file, catalog.selection().settings().photoMb());
    var ref =
        references.reserve(id, objectId, requestId, storage.bucket(), StorageLayout.of(storage), photo);
    if (ref.status().equals("PENDING")) {
      try {
        storage.put(
            ref.bucket(),
            ref.key(),
            JPEG,
            ref.size(),
            new ByteArrayInputStream(photo.bytes()),
            "draft reference");
        var info = storage.inspect(ref.bucket(), ref.key());
        if (info == null
            || !Long.valueOf(ref.size()).equals(info.contentLength())
            || !JPEG.equals(info.contentType()))
          throw new ApiException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE);
      } catch (RuntimeException e) {
        references.finish(ref.id(), false);
        throw new ApiException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE);
      }
      references.finish(ref.id(), true);
    }
    return ApiResponse.ok(ref.id());
  }

  @GetMapping("/{fileId}")
  public ResponseEntity<byte[]> view(@PathVariable UUID id, @PathVariable UUID fileId) {
    drafts.requireReadable(id);
    var ref =
        references.files(id, """
            file_id=? and (status='LINKED' or (status='UPLOADED' and exists (
              select from order_drafts d where d.id=draft_id and (d.schema_version=3 or
                (d.schema_version=2 and d.status='ACTIVE' and d.expires_at>clock_timestamp()
                 and d.body->>'step' in ('SERVICES','SERVICES_READY')
                 and exists(select from jsonb_array_elements(d.body->'objects') o
                            where o->>'id'=object_id::text))))))
            """, fileId).stream()
            .filter(
                f ->
                    f.bucket().equals(storage.bucket())
                        && StorageLayout.of(storage).drafts().matches(
                            f.key(), DraftReferenceRepository.suffix(id, f.object(), fileId)))
            .findFirst()
            .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
    try (var in = storage.open(ref.bucket(), ref.key()).inputStream()) {
      var data = in.readNBytes(ref.size() + 1);
      if (data.length != ref.size() || !DraftPhoto.digest(data).equals(ref.hash())) throw new IOException();
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .contentType(MediaType.IMAGE_JPEG)
          .body(data);
    } catch (IOException e) {
      throw new ApiException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE);
    }
  }
}
