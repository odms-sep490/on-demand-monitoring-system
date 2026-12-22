package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import jakarta.validation.Valid;

@RestController
@RequiredArgsConstructor
@ConditionalOnExpression("${odms.objects.admin-enabled:false} and ${odms.object-services.admin-enabled:false}"
    + " and ${odms.object-services.read-enabled:false} and ${odms.object-checklists.enabled:false}"
    + " and (${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false})")
@PreAuthorize("hasRole('ADMIN')")
public class ChecklistCatalogController {
  private final ChecklistCatalogRepository catalog;
  private final ChecklistRuleService rules;
  private static final String RULES = "/api/admin/monitoring-objects/checklist-rules";

  @GetMapping(RULES)
  public ApiResponse<ChecklistRuleService.View> rules(@Valid @ModelAttribute ChecklistRuleService.Key key) {
    return ApiResponse.ok(rules.get(key));
  }

  @PostMapping(RULES + "/preview")
  public ApiResponse<ChecklistRuleService.Impact> preview(@Valid @RequestBody ChecklistRuleService.Command command) {
    return ApiResponse.ok(rules.preview(command));
  }

  @PutMapping(RULES)
  public ApiResponse<ChecklistRuleService.View> apply(@Valid @RequestBody ChecklistRuleService.Command command) {
    return ApiResponse.ok(rules.apply(command));
  }

  @GetMapping("/api/admin/monitoring-objects/checklist-proposals")
  public ApiResponse<ChecklistCatalogRepository.View> get() {
    return ApiResponse.ok(catalog.load());
  }
}
