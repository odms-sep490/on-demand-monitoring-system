package com.ondemandmonitoring.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ondemandmonitoring.role.domain.Role;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.repository.UserRepository;
import com.ondemandmonitoring.user.service.AdminDashboardService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminDashboardControllerTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AdminDashboardService service = new AdminDashboardService(users);

    @Test
    void returnsAdminAccountOverviewWithoutTreatingUnverifiedUsersAsPending() throws Exception {
        assertThat(AdminDashboardController.class.getAnnotation(PreAuthorize.class).value())
                .isEqualTo("hasRole('ADMIN')");
        var groups = List.of(
                group(RoleCode.STAFF, true, 4), group(RoleCode.STAFF, false, 2),
                group(RoleCode.ADMIN, true, 1));
        when(users.countAccountsByRoleAndStatus()).thenReturn(groups);
        Role role = mock(Role.class);
        when(role.getCode()).thenReturn(RoleCode.STAFF);
        when(users.findTop5ByOrderByCreatedAtDescIdDesc()).thenReturn(List.of(
                User.builder().role(role).isActive(true).emailVerified(false).build(),
                User.builder().role(role).isActive(false).emailVerified(true).build()));

        MockMvcBuilders.standaloneSetup(new AdminDashboardController(service)).build()
                .perform(get("/api/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalAccounts").value(7))
                .andExpect(jsonPath("$.data.activeAccounts").value(5))
                .andExpect(jsonPath("$.data.inactiveAccounts").value(2))
                .andExpect(jsonPath("$.data.pendingAccounts").value(0))
                .andExpect(jsonPath("$.data.byRole.STAFF").value(6))
                .andExpect(jsonPath("$.data.recentAccounts[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.recentAccounts[1].status").value("INACTIVE"));
    }

    @Test
    void emptyDashboardHasNoAccounts() {
        var dashboard = service.getDashboard();
        assertThat(dashboard.totalAccounts()).isZero();
        assertThat(dashboard.byRole()).isEmpty();
        assertThat(dashboard.recentAccounts()).isEmpty();
    }

    private UserRepository.AccountCount group(RoleCode role, boolean active, long count) {
        var group = mock(UserRepository.AccountCount.class);
        when(group.getRoleCode()).thenReturn(role);
        when(group.getActive()).thenReturn(active);
        when(group.getAccountCount()).thenReturn(count);
        return group;
    }
}
