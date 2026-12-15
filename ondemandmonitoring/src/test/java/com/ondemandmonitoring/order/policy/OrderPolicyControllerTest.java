package com.ondemandmonitoring.order.policy;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.ondemandmonitoring.config.ActiveAccountFilter;
import com.ondemandmonitoring.config.SecurityConfig;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.*;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitConfig(classes = {SecurityConfig.class, ActiveAccountFilter.class, OrderPolicyController.class, OrderPolicyControllerTest.Beans.class})
@WebAppConfiguration
class OrderPolicyControllerTest {
    @Autowired WebApplicationContext context;
    MockMvc mvc;
    @BeforeEach void setup() { mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build(); }
    @Test void documentsAreReadableWithoutAuthenticationAndCannotBeCachedAsTheCurrentVersion() throws Exception {
        mvc.perform(get("/api/order-policies/current")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.retentionDays").value(30))
                .andExpect(jsonPath("$.data.translations.vi.terms.title").value("Điều khoản sử dụng dịch vụ"));
    }
    @Test void bothVersionedPdfDocumentsAreDownloadableWithoutAuthentication() throws Exception {
        for (String type : java.util.List.of("terms", "privacy"))
            mvc.perform(get("/api/order-policies/2026-12-06/vi/" + type + ".pdf"))
                    .andExpect(status().isOk()).andExpect(content().contentType("application/pdf"))
                    .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")));
    }
    @Test void versionedTextMatchesTheAcceptanceReference() throws Exception {
        var catalog = new OrderPolicyService(Clock.systemUTC()).current();
        mvc.perform(get("/api/order-policies/" + catalog.version()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(catalog.version()))
                .andExpect(jsonPath("$.data.contentHash").value(catalog.contentHash()));
    }
    @Configuration @EnableWebMvc static class Beans {
        @Bean OrderPolicyService policies() { return new OrderPolicyService(Clock.systemUTC()); }
        @Bean AuthenticatedUserResolver resolver() { return mock(AuthenticatedUserResolver.class); }
        @Bean @Qualifier("cognitoAccessTokenDecoder") JwtDecoder decoder() { return mock(JwtDecoder.class); }
    }
}
