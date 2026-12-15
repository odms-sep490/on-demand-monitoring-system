package com.ondemandmonitoring.user.service;

import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.dto.response.AdminDashboardResponse;
import com.ondemandmonitoring.user.dto.response.AdminDashboardResponse.RecentAccount;
import com.ondemandmonitoring.user.repository.UserRepository;
import java.util.EnumMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AdminDashboardService {

    private final UserRepository users;

    @Transactional(readOnly = true)
    public AdminDashboardResponse getDashboard() {
        var byRole = new EnumMap<RoleCode, Long>(RoleCode.class);
        long active = 0;
        long inactive = 0;
        for (var group : users.countAccountsByRoleAndStatus()) {
            byRole.merge(group.getRoleCode(), group.getAccountCount(), Long::sum);
            if (group.getActive()) {
                active += group.getAccountCount();
            } else {
                inactive += group.getAccountCount();
            }
        }
        var recent = users.findTop5ByOrderByCreatedAtDescIdDesc().stream()
                .map(user -> new RecentAccount(
                        user.getId(), user.getFullName(), user.getEmail(), user.getRole().getCode(),
                        user.getIsActive() ? "ACTIVE" : "INACTIVE", user.getEmailVerified(),
                        user.getCreatedAt(), user.getLastLoginAt()))
                .toList();
        // Users have a binary activation flag. Email verification is independent of approval.
        return new AdminDashboardResponse(active + inactive, active, 0, inactive, byRole, recent);
    }
}
