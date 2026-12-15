package com.ondemandmonitoring.user.dto.response;

import com.ondemandmonitoring.role.enumeration.RoleCode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record AdminDashboardResponse(
        long totalAccounts, long activeAccounts, long pendingAccounts, long inactiveAccounts,
        Map<RoleCode, Long> byRole, List<RecentAccount> recentAccounts) {

    public record RecentAccount(
            String id, String fullName, String email, RoleCode role, String status,
            boolean emailVerified, Instant createdAt, OffsetDateTime lastLoginAt) {}
}
