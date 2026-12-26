package com.ondemandmonitoring.auth.controller;

import com.ondemandmonitoring.auth.service.LogoutAllService;
import com.ondemandmonitoring.auth.service.RefreshTokenCookieService;
import com.ondemandmonitoring.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class SessionController {
    private final LogoutAllService sessions;
    private final RefreshTokenCookieService cookies;

    @PostMapping({"/api/auth/logout-all", "/api/v1/auth/logout-all"})
    public ApiResponse<Outcome> logoutAll(@AuthenticationPrincipal Jwt jwt, HttpServletResponse response) {
        boolean complete = sessions.logoutAll(jwt);
        cookies.clear(response);
        return ApiResponse.ok(new Outcome(complete));
    }

    public record Outcome(boolean providerConfirmed) {}
}
