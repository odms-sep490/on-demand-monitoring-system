package com.ondemandmonitoring.mission.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record TransferChecklistEvidenceRequest(
        @NotBlank String mediaId,
        @NotBlank String sourceExecutionId,
        @NotBlank String targetExecutionId,
        @NotNull @Min(0) Long sourceExpectedVersion,
        @NotNull @Min(0) Long targetExpectedVersion) {}
