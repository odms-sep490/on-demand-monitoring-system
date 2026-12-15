package com.ondemandmonitoring.order.policy;

import java.time.Instant;

public record OrderPolicyReceipt(String version, String contentHash, String locale, String acceptedBy, Instant acceptedAt) {}
