package com.ondemandmonitoring.mission.dto.response;

import com.ondemandmonitoring.delivery.policy.DeliveryMediaQuantityPolicy;
import com.ondemandmonitoring.mission.dto.request.MissionCustomerAllocationRequest.Selection;
import java.util.List;

public record MissionCustomerAllocationResponse(List<Selection> selections,
        DeliveryMediaQuantityPolicy.Summary quantity) {}
