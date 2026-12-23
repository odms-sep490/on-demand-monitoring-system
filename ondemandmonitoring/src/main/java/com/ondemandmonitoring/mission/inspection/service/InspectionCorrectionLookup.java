package com.ondemandmonitoring.mission.inspection.service;

import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrection;
import java.util.Optional;

public interface InspectionCorrectionLookup {
    boolean existsByMission_IdAndStatus(String missionId, com.ondemandmonitoring.mission.inspection.enums.InspectionCorrectionStatus status);
    Optional<InspectionCorrection> findById(String id);
}
