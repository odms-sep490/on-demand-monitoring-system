package com.ondemandmonitoring.mission.inspection.dto.request;

import jakarta.validation.constraints.*;
import jakarta.validation.Valid;
import java.util.List;
import com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionMode;
import com.ondemandmonitoring.mission.inspection.dto.request.InspectionCorrectionRequest.Item;

public record InspectionCorrectionDecision(
    @NotNull @PositiveOrZero Long expectedVersion,
    @NotBlank @Size(max = 2000) String note,
    @NotBlank String reviewToken,
    @Valid @Size(max = 100) List<@NotNull @Valid Item> items,
    InspectionCorrectionMode mode) {
  public InspectionCorrectionDecision(Long expectedVersion, String note, String reviewToken, List<Item> items) {
    this(expectedVersion, note, reviewToken, items, null);
  }
  public InspectionCorrectionDecision(Long expectedVersion, String note, String reviewToken) {
    this(expectedVersion, note, reviewToken, null, null);
  }
}
