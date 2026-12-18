package com.ondemandmonitoring.contract.template;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.contract.dto.ContractDownloadResponse;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders/{orderId}/contract-template")
@RequiredArgsConstructor
@PreAuthorize("hasRole('MANAGER')")
public class OrderContractTemplateController {
  private final ContractTemplateService service;

  @GetMapping
  public ApiResponse<ContractTemplate.Selection> current(@PathVariable String orderId) {
    return ApiResponse.ok(service.current(orderId).orElse(null));
  }

  @PostMapping("/download")
  public ApiResponse<ContractDownloadResponse> download(@PathVariable String orderId,
      @RequestParam UUID templateId) {
    return ApiResponse.ok(service.downloadForOrder(orderId, templateId));
  }
}
