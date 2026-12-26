package com.ondemandmonitoring.search;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.role.domain.Role;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.ondemandmonitoring.search.GlobalSearchService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GlobalSearchServiceTest {
    private final AuthenticatedUserResolver users = mock(AuthenticatedUserResolver.class);
    private final SearchRepository repository = mock(SearchRepository.class);
    private final GlobalSearchService service = new GlobalSearchService(users, repository);

    private TestingAuthenticationToken actor(RoleCode role) {
        var user = User.builder().role(Role.builder().active(true).code(role).build()).build();
        user.setId("actor");
        when(users.getCurrentUser()).thenReturn(user);
        return new TestingAuthenticationToken("actor", "", "ROLE_" + role);
    }

    @Test void foldsVietnameseAndRejectsInvalidTerms() {
        assertEquals("duong d1", normalize(" ĐƯỜNG    D1 "));
        assertEquals("giam sat", normalize("GIA\u0301M SA\u0301T"));
        for (String invalid : List.of(" ", "x", "__%", "x".repeat(81)))
            assertThrows(ApiException.class, () -> normalize(invalid));
    }

    @Test void typeRequestsCannotGrantAccountOrOrderVisibility() {
        var auth = actor(RoleCode.STAFF);
        var result = service.query(new Request("abc", List.of(Type.ACCOUNT, Type.ORDER), 4), auth);
        assertTrue(result.groups().isEmpty());
        verifyNoInteractions(repository);
    }

    @Test void mismatchedAuthorityDeniedBeforeSearch() {
        var auth = actor(RoleCode.ADMIN);
        actor(RoleCode.CUSTOMER);
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.query(new Request("abc", null, null), auth)).getStatus().value());
        verifyNoInteractions(repository);
    }

    @Test void passesActorToRepositoryAndLimitsResultsWithoutCounting() {
        var auth = actor(RoleCode.STAFF);
        var item = new Item("m", "o", "MS-1", "Order", null);
        when(repository.find(Type.MISSION, RoleCode.STAFF, "actor", "ms", 2))
                .thenReturn(List.of(item, new Item("m2", "o", "MS-2", "Order", null)));
        var result = service.query(new Request("MS", null, 1), auth);
        assertEquals(List.of(new Group(Type.MISSION, List.of(item), true)), result.groups());
        verify(repository, only()).find(Type.MISSION, RoleCode.STAFF, "actor", "ms", 2);
        assertThrows(ApiException.class, () -> service.query(new Request("MS", null, 11), auth));
    }

    @Test void isolatesRateLimitsAndResetsWindow() {
        for (int i=0; i<120; i++) service.acquire("one", i);
        assertEquals(429, assertThrows(ApiException.class, () -> service.acquire("one", 121)).getStatus().value());
        service.acquire("two", 121);
        service.acquire("one", TimeUnit.MINUTES.toNanos(1));
    }
}
