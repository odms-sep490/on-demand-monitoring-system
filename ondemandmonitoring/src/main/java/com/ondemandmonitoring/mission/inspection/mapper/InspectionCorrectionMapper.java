package com.ondemandmonitoring.mission.inspection.mapper;

import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrectionEvent;
import com.ondemandmonitoring.mission.inspection.domain.InspectionCorrectionItem;
import com.ondemandmonitoring.mission.inspection.dto.response.InspectionCorrectionResponse;
import org.mapstruct.*;

@Mapper(componentModel = "spring")
public interface InspectionCorrectionMapper {
  @Mapping(target = "executionId", source = "execution.id")
  @Mapping(target = "orderChecklistItemId", source = "execution.orderChecklistItemId")
  @Mapping(target = "content", source = "contentSnapshot")
  @Mapping(target = "replacement", ignore = true)
  InspectionCorrectionResponse.Item item(InspectionCorrectionItem item);

  InspectionCorrectionResponse.Event event(InspectionCorrectionEvent event);
}
