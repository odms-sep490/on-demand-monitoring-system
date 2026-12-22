package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class WorkflowApi {
    private final ObjectProvider<OrderWorkflowService> services;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.ondemandmonitoring.order.draft.OrderSubmission submissions;
    public record Capabilities(int contractVersion, boolean workflowRead, boolean submit) {}

    @GetMapping("/capabilities")
    public ApiResponse<Capabilities> capabilities() {
        var service = services.getIfAvailable();
        boolean read=service!=null && service.readable();
        return ApiResponse.ok(new Capabilities(1,read,read && submissions!=null));
    }

    @GetMapping("/{orderId}/allowed-actions")
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN','CUSTOMER') and @orderAuthorizationService.canViewOrder(#orderId)")
    public ApiResponse<OrderWorkflow.View> actions(@PathVariable String orderId) {
        var service = services.getIfAvailable();
        if (service == null) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        return ApiResponse.ok(service.describe(orderId)
                .orElseThrow(() -> new ApiException(ErrorCode.RESOURCE_NOT_FOUND)));
    }

    @GetMapping("/{orderId}/workflow-events")
    @PreAuthorize("hasAnyRole('MANAGER','ADMIN','CUSTOMER') and @orderAuthorizationService.canViewOrder(#orderId)")
    public ApiResponse<java.util.List<WorkflowHistory.Entry>> history(@PathVariable String orderId,
            @RequestParam(required=false) Long before) {
        var service = services.getIfAvailable();
        if (service==null) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        return ApiResponse.ok(service.history(orderId,before));
    }
}
