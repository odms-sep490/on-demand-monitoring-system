package com.ondemandmonitoring.contract.template;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.contract.dto.ContractDownloadResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin/contract-templates")
@RequiredArgsConstructor
@Validated
@PreAuthorize("hasRole('ADMIN')")
public class AdminContractTemplateController {
  private final ContractTemplateService service;

  @GetMapping
  public ApiResponse<List<ContractTemplate>> list() { return ApiResponse.ok(service.list()); }

  @GetMapping("/{id}")
  public ApiResponse<ContractTemplate> get(@PathVariable UUID id) {
    return ApiResponse.ok(service.get(id));
  }

  @PostMapping(consumes = "multipart/form-data")
  public ApiResponse<ContractTemplate> upload(@Valid @ModelAttribute ContractTemplate.Details details,
      @RequestPart("file") MultipartFile file, @RequestParam(defaultValue = "false") boolean activate) {
    return ApiResponse.ok(service.upload(details, file, activate));
  }

  @PatchMapping("/{id}")
  public ApiResponse<ContractTemplate> edit(@PathVariable UUID id,
      @RequestParam @PositiveOrZero long version, @Valid @RequestBody ContractTemplate.Details details) {
    return ApiResponse.ok(service.edit(id, version, details));
  }

  @PostMapping("/{id}/activate")
  public ApiResponse<ContractTemplate> activate(@PathVariable UUID id, @RequestParam @PositiveOrZero long version) {
    return ApiResponse.ok(service.activate(id, version));
  }

  @PostMapping("/{id}/archive")
  public ApiResponse<ContractTemplate> archive(@PathVariable UUID id, @RequestParam @PositiveOrZero long version) {
    return ApiResponse.ok(service.archive(id, version));
  }

  @PostMapping("/{id}/download")
  public ApiResponse<ContractDownloadResponse> download(@PathVariable UUID id) {
    return ApiResponse.ok(service.download(id));
  }
}
