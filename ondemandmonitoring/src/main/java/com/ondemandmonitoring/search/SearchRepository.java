package com.ondemandmonitoring.search;

import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.search.GlobalSearchService.Item;
import com.ondemandmonitoring.search.GlobalSearchService.Type;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
class SearchRepository {
    private final NamedParameterJdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Value("${app.global-search.contains:true}")
    private boolean contains;

    // All SQL identifiers below are constants. Keep the fold identical to the expression indexes.
    private static String fold(String column) {
        return "translate(normalize(lower(" + column + "), NFD), U&'\\0111\\0300\\0301\\0302\\0303\\0306\\0309\\031B\\0323','d')";
    }

    private static String match(String column) {
        return fold(column) + " LIKE :pattern ESCAPE '!'";
    }

    List<Item> find(Type type, RoleCode role, String userId, String term, int max) {
        String escaped = term.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        String prefix = escaped + "%";
        var args = Map.of("actor", userId, "exact", term, "prefix", prefix, "max", max,
                "pattern", !contains || term.length() < 3 ? prefix : "%" + prefix);
        String sql = switch (type) {
            case ORDER -> orderQuery(role);
            case MISSION -> missionQuery(role);
            case SERVICE -> """
                    SELECT s.id, NULL, left(s.name,100), left(s.code,80), left(s.description,350)
                    FROM services s WHERE %s AND (%s OR %s)
                    """.formatted(role == RoleCode.ADMIN ? "true" : "s.is_active",
                    match("s.code"), match("s.name")) + rank("s.code", "s.name", "s");
            case ACCOUNT -> """
                    SELECT u.id, NULL, coalesce(u.full_name, u.id),
                        left(u.email,1) || '***@' || split_part(u.email,'@',2), NULL
                    FROM users u WHERE %s OR %s
                    """.formatted(match("u.full_name"), match("u.email")) + rank("u.email", "u.full_name", "u");
        };
        return jdbc.query(sql, args, (rs, i) -> new Item(rs.getString(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5)));
    }

    // Bound each ranked branch after applying visibility. A common address or service can
    // match thousands of rows. Sorting all matches would defeat the small result limit.
    private static String topMatches(String scope, String from, String alias, String... predicates) {
        var branches = new java.util.ArrayList<String>();
        for (int i = 0; i < predicates.length; i++) {
            branches.add("""
                    (SELECT %1$s.id, %1$s.created_at, %2$d AS priority FROM %3$s
                     WHERE %4$s AND (%5$s)
                     ORDER BY %1$s.created_at DESC, %1$s.id LIMIT :max)
                    """.formatted(alias, i, from, scope, predicates[i]));
        }
        return """
                WITH candidates AS (%s), hits AS (
                    SELECT id, created_at, min(priority) AS priority FROM candidates
                    GROUP BY id, created_at ORDER BY priority, created_at DESC, id LIMIT :max
                )
                """.formatted(String.join(" UNION ALL ", branches));
    }

    private static String orderQuery(RoleCode role) {
        String scope = role == RoleCode.CUSTOMER ? "o.user_id=:actor" : "true";
        return topMatches(scope, "orders o", "o",
                fold("o.order_code") + "=:exact", match("o.order_code").replace(":pattern", ":prefix"),
                match("o.address").replace(":pattern", ":prefix"),
                match("o.order_code") + " OR " + match("o.address"),
                "o.service_id IN (SELECT id FROM services WHERE " + match("name") + ")")
                + """
                SELECT o.id, NULL, coalesce(o.order_code, left(s.name,100), o.id), left(o.address,120), NULL
                FROM hits h JOIN orders o ON o.id=h.id LEFT JOIN services s ON s.id=o.service_id
                ORDER BY h.priority, h.created_at DESC, h.id
                """;
    }

    private static String missionQuery(RoleCode role) {
        // Match the customer report owner gate and the staff /mine list, including historical assignments.
        String scope = switch (role) {
            case CUSTOMER -> "o.user_id=:actor";
            case MANAGER -> "true";
            case STAFF -> """
                    m.status <> 'PLANNING'
                    AND EXISTS (SELECT 1 FROM order_execution_plans p
                                WHERE p.order_id=m.order_id AND p.status='FINALIZED' AND p.revision>0)
                    AND EXISTS (SELECT 1 FROM mission_staff_assignments a
                                WHERE a.mission_id=m.id AND a.staff_id=:actor)
                    """;
            default -> "false";
        };
        String device = role == RoleCode.STAFF ? """
                m.id IN (SELECT d.mission_id FROM mission_device_assignments d
                         JOIN devices v ON v.id=d.device_id
                         WHERE d.is_current AND d.released_at IS NULL AND %s)
                """.formatted(match("v.device_code")) : "false";
        String from = "missions m JOIN orders o ON o.id=m.order_id";
        return topMatches(scope, from, "m",
                fold("m.mission_code") + "=:exact", match("m.mission_code").replace(":pattern", ":prefix"),
                match("o.order_code").replace(":pattern", ":prefix"),
                match("m.mission_code"), match("o.order_code") + " OR " + match("o.address"), device)
                + """
                SELECT m.id, o.id, coalesce(m.mission_code,m.id), o.order_code, NULL
                FROM hits h JOIN missions m ON m.id=h.id JOIN orders o ON o.id=m.order_id
                ORDER BY h.priority, h.created_at DESC, h.id
                """;
    }

    private static String rank(String code, String name, String alias) {
        return """
                 ORDER BY CASE WHEN %1$s=:exact THEN 0 WHEN %1$s LIKE :prefix ESCAPE '!' THEN 1
                               WHEN %2$s LIKE :prefix ESCAPE '!' THEN 2 ELSE 3 END,
                          %3$s.created_at DESC, %3$s.id
                 LIMIT :max
                """.formatted(fold(code), fold(name), alias);
    }
}
