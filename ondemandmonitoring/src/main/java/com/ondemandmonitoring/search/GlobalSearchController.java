package com.ondemandmonitoring.search;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('CUSTOMER','MANAGER','STAFF','ADMIN')")
public class GlobalSearchController {
    private final GlobalSearchService search;

    @Value("${app.global-search.enabled:false}")
    private boolean enabled;

    @Value("${app.global-search.roles:CUSTOMER,MANAGER,ADMIN,STAFF}")
    private Set<String> roles;

    private boolean available(Authentication authentication) {
        return enabled && authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().startsWith("ROLE_") && roles.contains(a.getAuthority().substring(5)));
    }

    @GetMapping("/enabled")
    public ResponseEntity<ApiResponse<Boolean>> enabled(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(available(authentication)));
    }

    @PostMapping("/query")
    public ResponseEntity<ApiResponse<GlobalSearchService.Results>> query(
            @RequestBody GlobalSearchService.Request request, Authentication authentication) {
        if (!available(authentication)) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(search.query(request, authentication)));
    }
}
