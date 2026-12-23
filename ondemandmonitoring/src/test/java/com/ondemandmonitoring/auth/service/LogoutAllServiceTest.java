package com.ondemandmonitoring.auth.service;

import com.ondemandmonitoring.auth.port.out.IdentityProviderPort;
import com.ondemandmonitoring.user.domain.UserIdentity;
import com.ondemandmonitoring.user.repository.UserIdentityRepository;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LogoutAllServiceTest {
    @Test void reportsUnconfirmedLogoutWhenProviderAndFallbackFail() {
        var who = mock(AuthenticatedUserResolver.class);
        when(who.getCurrentUserId()).thenReturn("u");
        var links = mock(UserIdentityRepository.class);
        when(links.findAllByUserId("u")).thenReturn(List.of(
                UserIdentity.builder().cognitoSub("a").cognitoUsername("self").build(),
                UserIdentity.builder().cognitoSub("b").cognitoUsername("other").build()));
        var provider = mock(IdentityProviderPort.class);
        doThrow(new RuntimeException()).when(provider).globalSignOut("at");
        doThrow(new RuntimeException()).when(provider).signOutLinkedUser("self");
        var service = new LogoutAllService(who,links,provider);
        assertFalse(service.logoutAll(Jwt.withTokenValue("at").header("alg","fixture").subject("a").claim("scope","aws.cognito.signin.user.admin").build()));
        var sequence = inOrder(provider);
        sequence.verify(provider).globalSignOut("at");
        sequence.verify(provider).signOutLinkedUser("self");
        sequence.verify(provider).signOutLinkedUser("other");
    }
}
