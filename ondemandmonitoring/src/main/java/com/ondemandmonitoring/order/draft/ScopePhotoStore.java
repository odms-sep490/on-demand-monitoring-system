package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.media.service.StorageLayout;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import java.io.*;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@ConditionalOnExpression(
    "${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false}")
public class ScopePhotoStore implements ObjectCleanupGuard {
  private final JdbcTemplate db;
  private final IMediaObjectStorage storage;
  private final ObjectCleanupOutbox outbox;
  private final TransactionTemplate transactions;

  record Photo(
      UUID file,
      String order,
      UUID object,
      UUID draft,
      String bucket,
      String source,
      String permanent,
      int size,
      String hash) {}

  private static final String SELECT =
      """
select r.file_id,s.order_id,r.object_id,r.draft_id,r.bucket,r.object_key,s.permanent_key,r.size_bytes,r.sha256
from order_scope_files s join order_draft_references r on r.file_id=s.file_id
""";

  private List<Photo> photos(String where, Object... values) {
    return db.query(
        SELECT + where,
        (r, i) ->
            new Photo(
                r.getObject(1, UUID.class),
                r.getString(2),
                r.getObject(3, UUID.class),
                r.getObject(4, UUID.class),
                r.getString(5),
                r.getString(6),
                r.getString(7),
                r.getInt(8),
                r.getString(9)),
        values);
  }

  private String destination(Photo p) {
    return StorageLayout.of(storage).references().write() + suffix(p);
  }

  private String suffix(Photo p) {
    return p.order
        + "/objects/"
        + p.object
        + "/references/"
        + p.file
        + ".jpg";
  }

  private boolean valid(Photo p) {
    return p.bucket.equals(storage.bucket())
        && StorageLayout.of(storage).drafts().matches(
            p.source, DraftReferenceRepository.suffix(p.draft, p.object, p.file))
        && (p.permanent == null || StorageLayout.of(storage).references().matches(p.permanent, suffix(p)));
  }

  private byte[] verified(Photo p, String key) {
    try (var in = storage.open(p.bucket, key).inputStream()) {
      var bytes = in.readNBytes(p.size + 1);
      if (bytes.length != p.size
          || !HexFormat.of()
              .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
              .equals(p.hash)) throw new IOException();
      return bytes;
    } catch (IOException | NoSuchAlgorithmException e) {
      throw new ApiException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE);
    }
  }

  byte[] view(String order, UUID revision, UUID file) {
    var p =
        photos(
                "where s.order_id=? and s.file_id=? and exists(select 1 from"
                    + " order_reference_revision_links a join order_scope_revisions v on v.id=a.revision_id"
                    + " where a.file_id=s.file_id and a.revision_id=? and v.order_id=s.order_id)",
                order,
                file,
                revision)
            .stream()
            .filter(this::valid)
            .findFirst()
            .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
    if (p.permanent != null) return verified(p, p.permanent);
    try {
      return verified(p, p.source);
    } catch (RuntimeException failure) {
      // Promotion can commit and remove staging between the lookup and the GET.
      var promoted =
          photos("where s.order_id=? and s.file_id=? and s.permanent_key is not null", order, file)
              .stream()
              .filter(this::valid)
              .findFirst();
      if (promoted.isPresent()) return verified(p, promoted.get().permanent);
      throw failure;
    }
  }

  // A committed row is the durable copy queue. Retrying overwrites only the same immutable bytes.
  @Scheduled(
      fixedDelayString = "${odms.objects.scope-copy-ms:60000}",
      initialDelayString = "${odms.objects.scope-copy-ms:60000}")
  public void promote() {
    var batch =
        transactions.execute(
            tx -> {
              var list =
                  photos(
                      "where s.permanent_key is null and s.retry_at<=now() and r.bucket=? order by"
                          + " s.retry_at limit 5 for update of s skip locked",
                      storage.bucket());
              for (var p : list)
                db.update(
                    "update order_scope_files set attempts=attempts+1,retry_at=now()+interval '5"
                        + " minutes' where file_id=?",
                    p.file);
              return list;
            });
    for (var p : batch) {
      if (!valid(p)) continue;
      try {
        String target = destination(p);
        storage.copy(p.bucket, p.source, target);
        verified(p, target);
        transactions.executeWithoutResult(
            tx -> {
              if (db.update(
                      "update order_scope_files set permanent_key=?,retry_at=null where file_id=?"
                          + " and permanent_key is null",
                      target,
                      p.file)
                  == 1) outbox.enqueue(p.bucket, p.source, type(), p.file.toString());
            });
      } catch (RuntimeException e) {
        org.slf4j.LoggerFactory.getLogger(getClass())
            .warn("Order reference copy pending for {} ({})", p.file, e.getClass().getSimpleName());
      }
    }
  }

  public String type() {
    return "SCOPE_STAGING";
  }

  public Decision inspect(String bucket, String key, String owner) {
    var row = photos("where s.file_id=? and s.permanent_key is not null", UUID.fromString(owner));
    return row.size() == 1
            && valid(row.getFirst())
            && bucket.equals(row.getFirst().bucket)
            && key.equals(row.getFirst().source)
        ? Decision.DELETE
        : Decision.DEFER;
  }
}
