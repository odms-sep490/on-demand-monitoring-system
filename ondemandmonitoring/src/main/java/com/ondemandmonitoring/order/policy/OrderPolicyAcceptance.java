package com.ondemandmonitoring.order.policy;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.*;

@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class OrderPolicyAcceptance {
    @Column(name = "policy_version", length = 20, updatable = false)
    private String version;
    @Column(name = "policy_content_hash", length = 64, updatable = false)
    private String contentHash;
    @Column(name = "policy_locale", length = 5, updatable = false)
    private String locale;
    @Column(name = "policy_accepted_by", length = 100, updatable = false)
    private String acceptedBy;
    @Column(name = "policy_accepted_at", updatable = false)
    private Instant acceptedAt;
    @Column(name = "policy_snapshot", columnDefinition = "text", updatable = false)
    private String snapshot;
}
