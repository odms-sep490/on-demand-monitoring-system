package com.ondemandmonitoring.mission.controller;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.mission.dto.response.ManagerMissionActionResponse;
import com.ondemandmonitoring.mission.service.impl.ManagerMissionActionService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/manager/mission-actions")
@PreAuthorize("hasAnyRole('MANAGER','ADMIN')")
public class ManagerMissionActionController {
  private final ManagerMissionActionService service;
  @GetMapping
  public ApiResponse<List<ManagerMissionActionResponse>> list() { return ApiResponse.ok(service.list()); }
}
