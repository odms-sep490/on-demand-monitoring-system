package com.ondemandmonitoring.order.catalog;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "odms.objects.admin-enabled", havingValue = "true")
@RequestMapping("/api/admin/monitoring-objects")
@PreAuthorize("hasRole('ADMIN')")
public class AdminObjectCatalogController {
  private final ObjectCatalogService service;

  @GetMapping
  public ApiResponse<ObjectCatalog> catalog() {
    return ApiResponse.ok(service.catalog());
  }

  @PostMapping("/types")
  public ApiResponse<ObjectCatalog> createType(
      @RequestParam long version, @Valid @RequestBody ObjectType value) {
    return ApiResponse.ok(service.saveType(version, null, value));
  }

  @PutMapping("/types/{code}")
  public ApiResponse<ObjectCatalog> updateType(
      @RequestParam long version, @PathVariable String code, @Valid @RequestBody ObjectType value) {
    return ApiResponse.ok(service.saveType(version, code, value));
  }

  @DeleteMapping("/types/{code}")
  public ApiResponse<ObjectCatalog> deleteType(
      @RequestParam long version, @PathVariable String code) {
    return ApiResponse.ok(service.delete(version, code, true));
  }

  @PostMapping("/fields")
  public ApiResponse<ObjectCatalog> createField(
      @RequestParam long version, @Valid @RequestBody Field value) {
    return ApiResponse.ok(service.saveField(version, null, value));
  }

  @PutMapping("/fields/{code}")
  public ApiResponse<ObjectCatalog> updateField(
      @RequestParam long version, @PathVariable String code, @Valid @RequestBody Field value) {
    return ApiResponse.ok(service.saveField(version, code, value));
  }

  @DeleteMapping("/fields/{code}")
  public ApiResponse<ObjectCatalog> deleteField(
      @RequestParam long version, @PathVariable String code) {
    return ApiResponse.ok(service.delete(version, code, false));
  }

  @PutMapping("/rules")
  public ApiResponse<ObjectCatalog> rules(
      @RequestParam long version, @Valid @RequestBody Rules rules) {
    return ApiResponse.ok(service.saveRules(version, rules));
  }

  @PutMapping("/settings")
  public ApiResponse<ObjectCatalog> settings(
      @RequestParam long version, @Valid @RequestBody Limits settings) {
    return ApiResponse.ok(service.saveLimits(version, settings));
  }
}
