package com.ondemandmonitoring.delivery.service;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ondemandmonitoring.delivery.controller.ManagerResultRevisionCaseController;
import com.ondemandmonitoring.mission.service.IMissionService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitConfig(ResultRevisionCaseReadControllerTest.Config.class)
@WebAppConfiguration
class ResultRevisionCaseReadControllerTest {
    @Autowired WebApplicationContext context;
    @Autowired IResultRevisionCaseService service;
    MockMvc mvc;
    @BeforeEach void setup() {
        reset(service);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }
    @Test void managerAndAdminReadTheExactOrderAndCase() throws Exception {
        for (String role : new String[]{"MANAGER", "ADMIN"}) {
            mvc.perform(get("/api/manager/orders/order/result-revision-cases/closed-case")
                    .with(user("reader").roles(role))).andExpect(status().isOk());
        }
        verify(service, times(2)).getByOrderAndCaseId("order", "closed-case");
    }
    @Test void customerAndStaffCannotReadManagerRequestHistory() throws Exception {
        for (String role : new String[]{"CUSTOMER", "STAFF"}) {
            mvc.perform(get("/api/manager/orders/order/result-revision-cases/closed-case")
                    .with(user("reader").roles(role))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }
    @Test void currentRequestRouteKeepsTheActiveRequestContract() throws Exception {
        mvc.perform(get("/api/manager/orders/order/result-revision-case")
                .with(user("manager").roles("MANAGER"))).andExpect(status().isOk());
        verify(service).getByOrderId("order");
        verify(service, never()).getByOrderAndCaseId(anyString(), anyString());
    }
    @Configuration @EnableWebMvc @EnableWebSecurity @EnableMethodSecurity
    static class Config {
        @Bean IResultRevisionCaseService service() { return mock(IResultRevisionCaseService.class); }
        @Bean IMissionService missions() { return mock(IMissionService.class); }
        @Bean ManagerResultRevisionCaseController controller(IResultRevisionCaseService service, IMissionService missions) {
            return new ManagerResultRevisionCaseController(service, missions);
        }
        @Bean SecurityFilterChain chain(HttpSecurity http) throws Exception {
            return http.csrf(csrf -> csrf.disable()).authorizeHttpRequests(a -> a.anyRequest().authenticated())
                    .httpBasic(Customizer.withDefaults()).build();
        }
    }
}
