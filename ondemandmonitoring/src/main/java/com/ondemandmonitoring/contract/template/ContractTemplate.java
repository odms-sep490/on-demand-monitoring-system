package com.ondemandmonitoring.contract.template;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.UUID;

public record ContractTemplate(
    UUID id, int versionNumber, String name, String description, String changeNote,
    Status status, String originalFileName, long fileSize, String checksumSha256,
    String createdBy, Instant createdAt, String updatedBy, Instant updatedAt,
    String activatedBy, Instant activatedAt, String archivedBy, Instant archivedAt, long version) {
  public enum Status { DRAFT, ACTIVE, ARCHIVED }

  public record Details(@NotBlank @Size(max = 255) String name,
                        @Size(max = 1000) String description,
                        @Size(max = 1000) String changeNote) {}

  public record Selection(UUID id, int versionNumber, String name, String description, Instant activatedAt) {}

  public Selection selection() {
    return new Selection(id, versionNumber, name, description, activatedAt);
  }
}
