package com.ondemandmonitoring.order.policy;

import jakarta.validation.constraints.Size;

public record OrderPolicyReference(@Size(max = 20) String version,
                                   @Size(max = 64) String contentHash,
                                   @Size(max = 5) String locale) {}
