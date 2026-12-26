package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.media.service.StorageLayout;

import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.wizard-enabled", havingValue = "true")
public class DraftReferenceCleanup implements ObjectCleanupGuard {
  private final JdbcTemplate db;
  private final ObjectCleanupProperties settings;
  private final ObjectCleanupOutbox outbox;
  private final IMediaObjectStorage storage;

  public String type() {
    return "DRAFT_REFERENCE";
  }

  @Scheduled(
      fixedDelayString = "${odms.objects.reference-sweep-ms:3600000}",
      initialDelayString = "${odms.objects.reference-sweep-ms:3600000}")
  @Transactional
  public void sweep() {
    boolean recovery = Boolean.TRUE.equals(db.queryForObject(
        "select to_regclass('order_draft_recovery_points') is not null",Boolean.class));
    if (recovery && Boolean.TRUE.equals(db.queryForObject(
        "select to_regclass('checklist_change_receipts') is not null",Boolean.class)))
      db.update("""
          delete from checklist_change_receipts where (draft_id,operation_id) in (
            select r.draft_id,r.operation_id from checklist_change_receipts r join order_drafts d on d.id=r.draft_id
            where r.expires_at<=now() or d.status<>'ACTIVE' or d.expires_at<=now()
            order by r.expires_at limit 500 for update of r skip locked)
          """);
    if (recovery) db.update("""
        delete from order_draft_recovery_points where (draft_id,result_version) in (
          select p.draft_id,p.result_version from order_draft_recovery_points p join order_drafts d on d.id=p.draft_id
          where p.expires_at<=now() or d.status<>'ACTIVE' or d.expires_at<=now()
          order by p.expires_at limit ? for update of d,p skip locked)
        """,settings.getBatchSize());
    if (!settings.isEnabled()) return;
    var rows =
        db.queryForList(
            """
            select r.* from order_draft_references r join order_drafts d on d.id=r.draft_id
            where r.bucket=? and
            ((r.status='LINKED' and (d.status<>'ACTIVE' or d.expires_at<=now()))
            or (r.status<>'LINKED' and r.changed_at<=now()-interval '24 hours'))
            and not exists(select 1 from order_reference_revision_links l where l.file_id=r.file_id)
            %s
            order by r.changed_at limit ? for update of d,r skip locked
            """.formatted(recovery
                ? "and not exists(select 1 from order_draft_recovery_files pin where pin.file_id=r.file_id)"
                : ""),
            storage.bucket(),
            settings.getBatchSize());
    for (var row : rows) {
      var id = (UUID) row.get("file_id");
      var key = (String) row.get("object_key");
      if (!(StorageLayout.of(storage).drafts() + DraftReferenceRepository.suffix(
              (UUID) row.get("draft_id"), (UUID) row.get("object_id"), id)).equals(key)) continue;
      // FK RESTRICT also prevents a concurrent revision pin racing the outbox handoff.
      db.update("delete from order_draft_references where file_id=?", id);
      outbox.enqueue(storage.bucket(), key, type(), id.toString());
    }
  }

  public Decision inspect(String bucket, String key, String ownerId) {
    var start = StorageLayout.of(storage).drafts();
    if (!bucket.equals(storage.bucket()) || key == null || !key.startsWith(start)) return Decision.DEFER;
    var parts = key.substring(start.length()).split("/", -1);
    var id = UUID.fromString(ownerId);
    if (parts.length != 5
        || !key.equals(
            start + DraftReferenceRepository.suffix(
                UUID.fromString(parts[0]), UUID.fromString(parts[2]), id)))
      return Decision.DEFER;
    return Boolean.TRUE.equals(
            db.queryForObject(
                "select exists(select 1 from order_draft_references where file_id=? or (bucket=?"
                    + " and object_key=?))",
                Boolean.class,
                id,
                bucket,
                key))
        ? Decision.REFERENCED
        : Decision.DELETE;
  }
}
