package com.ondemandmonitoring.order.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class OrderChecklistUpdateRequest {
    @NotNull(message = "expectedRevision is required")
    @Min(value = 0, message = "expectedRevision must be >= 0")
    private Long expectedRevision;

    @Valid
    @NotEmpty(message = "Select at least one checklist item")
    @Size(max = 100)
    private List<OrderChecklistUpdateItemRequest> items;

    /**
     * Optional new service for the Order. When it differs from the current service, the checklist is
     * rebuilt from catalog/custom items of the new service and the deliverables are remapped to it.
     */
    @Size(max = 64)
    private String serviceId;
}

