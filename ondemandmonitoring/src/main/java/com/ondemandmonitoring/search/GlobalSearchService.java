package com.ondemandmonitoring.search;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class GlobalSearchService {
    public enum Type { ORDER, MISSION, SERVICE, ACCOUNT }
    public record Request(String query, List<Type> types, Integer limit) {
        @JsonAnySetter
        public void rejectUnknown(String key, Object value) {
            throw new IllegalArgumentException("Unexpected search parameter");
        }
    }
    public record Item(String id, String orderId, String title, String subtitle, String description) {}
    public record Group(Type type, List<Item> items, boolean hasMore) {}
    public record Results(List<Group> groups) {}

    @org.springframework.beans.factory.annotation.Value("${app.global-search.types:ORDER,MISSION,SERVICE,ACCOUNT}")
    private Set<Type> enabledTypes = EnumSet.allOf(Type.class);

    private final AuthenticatedUserResolver users;
    private final SearchRepository repository;
    private final Map<String, Window> windows = new HashMap<>();
    private record Window(long start, int count) {}

    // Per-instance limit. Bound memory even when many different accounts connect.
    synchronized void acquire(String id, long now) {
        long minute = TimeUnit.MINUTES.toNanos(1);
        Window window = windows.get(id);
        if (window == null || now - window.start >= minute) {
            if (windows.size() >= 10000) {
                windows.values().removeIf(w -> now - w.start >= minute);
                if (windows.size() >= 10000) throw throttled();
            }
            window = new Window(now, 0);
        }
        if (window.count >= 120) throw throttled();
        windows.put(id, new Window(window.start, window.count + 1));
    }

    private ApiException throttled() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Search rate limit reached");
    }

    static String normalize(String raw) {
        if (raw == null || raw.length() > 256) throw new ApiException(ErrorCode.INVALID_REQUEST);
        String value = Normalizer.normalize(raw, Normalizer.Form.NFD)
                .toLowerCase(Locale.ROOT).replace('đ', 'd')
                .replaceAll("[\u0300\u0301\u0302\u0303\u0306\u0309\u031b\u0323]", "")
                .replaceAll("(?U)\\s+", " ").trim();
        if (value.length() < 2 || value.length() > 80 || value.codePoints().noneMatch(Character::isLetterOrDigit))
            throw new ApiException(ErrorCode.INVALID_REQUEST);
        return value;
    }

    @Transactional(readOnly = true, timeout = 3)
    public Results query(Request request, Authentication authentication) {
        var user = users.getCurrentUser();
        var role = user.getRole();
        if (role == null || !role.isActive() || role.getCode() == null ||
                authentication.getAuthorities().stream().noneMatch(a -> ("ROLE_" + role.getCode()).equals(a.getAuthority())))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        acquire(user.getId(), System.nanoTime());
        String term = normalize(request.query);
        int limit = request.limit == null ? 4 : request.limit;
        if (limit < 1 || limit > 10 || (request.types != null &&
                (request.types.size() > Type.values().length || request.types.stream().anyMatch(Objects::isNull))))
            throw new ApiException(ErrorCode.INVALID_REQUEST);

        RoleCode actor = role.getCode();
        List<Type> allowed = switch (actor) {
            case CUSTOMER, MANAGER -> List.of(Type.ORDER, Type.MISSION, Type.SERVICE);
            case STAFF -> List.of(Type.MISSION);
            case ADMIN -> List.of(Type.ACCOUNT, Type.SERVICE);
        };
        var selected = allowed.stream().filter(enabledTypes::contains)
                .filter(t -> request.types == null || request.types.contains(t)).toList();
        int size = selected.size() > 1 ? Math.min(4, limit) : limit;
        var groups = new ArrayList<Group>();
        for (Type type : selected) {
            var rows = repository.find(type, actor, user.getId(), term, size + 1);
            if (!rows.isEmpty()) groups.add(new Group(type, rows.stream().limit(size).toList(), rows.size() > size));
        }
        groups.sort(Comparator.comparing(g -> !term.equalsIgnoreCase(g.items.getFirst().title())));
        return new Results(groups);
    }
}
