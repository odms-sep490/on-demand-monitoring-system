package com.ondemandmonitoring.contract.template;

import com.ondemandmonitoring.media.service.StorageLayout;

import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.contract.dto.ContractDownloadResponse;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContractTemplateStorage implements ObjectCleanupGuard {
  private final IMediaObjectStorage storage;
  private final ObjectCleanupOutbox cleanup;
  private final JdbcTemplate db;
  private final Clock clock;

  @Override public String type() { return "CONTRACT_TEMPLATE"; }

  private String key(String id) {
    return StorageLayout.of(storage).templates().write() + id + "/template.docx";
  }

  @Override
  public Decision inspect(String bucket, String key, String ownerId) {
    // Also recognize reservations created before templates moved under the contract prefix.
    if (ownerId == null || !ownerId.matches("[0-9a-f-]{36}")
        || (!StorageLayout.of(storage).templates().matches(key, ownerId + "/template.docx")
            && !(StorageLayout.of(storage).root().isEmpty() && ("contract-templates/" + ownerId + "/template.docx").equals(key))))
      return Decision.DEFER;
    return Boolean.TRUE.equals(db.queryForObject(
        "SELECT EXISTS(SELECT 1 FROM contract_templates WHERE s3_bucket=? AND s3_key=?)",
        Boolean.class, bucket, key)) ? Decision.REFERENCED : Decision.DELETE;
  }

  ContractTemplateRepository.Location store(UUID id, ContractDocxValidator.Document file) {
    String bucket = storage.bucket();
    String key = key(id.toString());
    String reservation = cleanup.reserveUpload(bucket, key, type(), id.toString());
    cleanup.protectReservation(reservation);
    try {
      storage.put(bucket, key, ContractDocxValidator.MIME, file.bytes().length,
          new ByteArrayInputStream(file.bytes()), "contract-template");
    } catch (RuntimeException e) {
      throw new ApiException(ErrorCode.CONTRACT_STORAGE_UNAVAILABLE);
    }
    cleanup.cancelReservation(reservation);
    return new ContractTemplateRepository.Location(bucket, key);
  }

  void verify(ContractTemplateRepository.Location location, long size) {
    try {
      var info = storage.inspect(location.bucket(), location.key());
      if (info == null || info.contentLength() == null || info.contentLength() != size
          || !ContractDocxValidator.MIME.equals(info.contentType())) throw new IllegalStateException();
    } catch (RuntimeException e) {
      throw new ApiException(ErrorCode.CONTRACT_STORAGE_UNAVAILABLE);
    }
  }

  ContractDownloadResponse download(ContractTemplateRepository.Location location, long size, String name) {
    verify(location, size);
    try {
      return new ContractDownloadResponse(
          storage.createPresignedDownloadUrl(location.bucket(), location.key(), name),
          clock.instant().plusSeconds(storage.presignedUrlExpiresSeconds()), name);
    } catch (RuntimeException e) {
      throw new ApiException(ErrorCode.CONTRACT_STORAGE_UNAVAILABLE);
    }
  }
}
