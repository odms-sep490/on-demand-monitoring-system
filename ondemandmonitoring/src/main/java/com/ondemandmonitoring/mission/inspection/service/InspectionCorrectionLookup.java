package com.ondemandmonitoring.mission.inspection.service;

import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection;
import java.util.Optional;

@FunctionalInterface
public interface InspectionCorrectionLookup {
    Optional<InspectionCorrection> findById(String id);
}
