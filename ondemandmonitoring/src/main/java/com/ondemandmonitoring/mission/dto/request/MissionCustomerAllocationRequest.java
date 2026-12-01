package com.ondemandmonitoring.mission.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

/** Atomic changes for a transfer or a reviewed allocation preview. */
public record MissionCustomerAllocationRequest(
        @NotEmpty @Size(max = 500) List<@Valid Selection> selections,
        boolean confirmSurplus) {
    public record Selection(@NotBlank String executionId, @NotNull @Min(0) Long expectedVersion,
                            @NotNull @Size(max = 1000) List<@NotBlank String> evidenceIds) {}
}
