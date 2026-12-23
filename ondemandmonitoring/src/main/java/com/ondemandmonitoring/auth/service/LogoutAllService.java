package com.ondemandmonitoring.auth.service;

import com.ondemandmonitoring.auth.port.out.IdentityProviderPort;
import com.ondemandmonitoring.user.repository.UserIdentityRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import java.util.HashSet;

@Service
@RequiredArgsConstructor
@Slf4j
public class LogoutAllService {
    private final AuthenticatedUserResolver current;
    private final UserIdentityRepository identities;
    private final IdentityProviderPort provider;

    public boolean logoutAll(Jwt jwt) {
        String id = current.getCurrentUserId();
        var linked = identities.findAllByUserId(id);
        boolean complete = true;
        var seen = new HashSet<String>();
        // Hosted social logins may not include the self-service Cognito scope.
        String scope = jwt.getClaimAsString("scope");
        if (scope != null && java.util.Arrays.asList(scope.split(" ")).contains("aws.cognito.signin.user.admin")) {
            try {
                provider.globalSignOut(jwt.getTokenValue());
                seen.add(jwt.getSubject());
            } catch (RuntimeException ex) {
                log.warn("Global sign-out needs fallback userId={} type={}", id, ex.getClass().getSimpleName());
            }
        }
        for (var identity : linked) {
            if (!seen.add(identity.getCognitoSub())) continue;
            try {
                provider.signOutLinkedUser(identity.getCognitoUsername());
            } catch (RuntimeException ex) {
                complete = false;
                log.warn("LOGOUT_ALL_SESSIONS_FAILED linked userId={} type={}", id, ex.getClass().getSimpleName());
            }
        }
        complete &= seen.contains(jwt.getSubject());
        log.info("LOGOUT_ALL_SESSIONS userId={} providerConfirmed={}", id, complete);
        return complete;
    }
}
