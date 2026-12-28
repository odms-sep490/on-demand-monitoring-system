package com.ondemandmonitoring.order.objectservice;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.dto.response.OrderCreateResponse;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Model;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.OrderServiceSummary;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Only called with orders already filtered by the caller's authorization rules. */
@Component
@RequiredArgsConstructor
public class OrderServiceReader {
    private final JdbcTemplate jdbc;

    public record View(UUID revision, OrderServiceSummary summary) {
        public String label() { return String.join(", ", summary.serviceNames()); }
    }

    public static boolean multiple(Order order) {
        return order != null && order.getServiceModel() == Model.OBJECT_SERVICES;
    }

    public static void requireSingle(Order order) {
        if (multiple(order)) throw new ApiException(ErrorCode.INVALID_REQUEST,
            "Đơn có dịch vụ theo đối tượng hiện chỉ hỗ trợ xem phạm vi.");
    }

    public static String legacyLabel(Order order) {
        requireSingle(order);
        return order.getService().getName();
    }

    public static String serviceLabel(Order order, OrderServiceReader reader) {
        if (order == null) return "";
        if (!multiple(order)) {
            return order.getService() == null ? "" : order.getService().getName();
        }
        if (reader != null) {
            var view = reader.read(List.of(order)).get(order.getId());
            if (view != null && view.label() != null && !view.label().isBlank()) {
                return view.label();
            }
        }
        return "Dịch vụ theo đối tượng";
    }

    public static void single(OrderCreateResponse response) {
        var name = response.getServiceName();
        int count = response.getServiceId() == null ? 0 : 1;
        response.setServiceModel(Model.SINGLE_SERVICE);
        response.setServiceSummary(new OrderServiceSummary(Model.SINGLE_SERVICE,
            response.getScopeRevisionId() == null ? 0 : 1, count, count, 0,
            name == null ? List.of() : List.of(name), null));
    }

    public static void apply(OrderCreateResponse response, View view) {
        if (view == null) throw new ApiException(ErrorCode.INVALID_REQUEST, "Thiếu phiên bản phạm vi.");
        response.setServiceModel(Model.OBJECT_SERVICES);
        response.setServiceId(null);
        response.setServiceName(view.label());
        response.setServiceSummary(view.summary());
        response.setScopeRevisionId(view.revision());
        response.setCanEditChecklist(false);
        response.setChecklistEditBlockedReason("Đơn có dịch vụ theo đối tượng hiện chỉ hỗ trợ xem phạm vi.");
    }

    // Phase 2 submissions have exactly one object. Older orders have no scope.
    public Map<String, UUID> singleHeads(List<Order> orders) {
        if (orders.isEmpty()) return Map.of();
        var result = new HashMap<String, UUID>();
        new NamedParameterJdbcTemplate(jdbc).query(
            "select order_id,current_id from order_scope_heads where order_id in (:ids)",
            Map.of("ids", orders.stream().map(Order::getId).toList()), rs -> {
                result.put(rs.getString(1), rs.getObject(2, UUID.class));
            });
        return result;
    }

    public Map<String,View> read(List<Order> orders) {
        var ids = orders.stream().filter(OrderServiceReader::multiple).map(Order::getId).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        return readIds(ids);
    }

    Map<String,View> readIds(Collection<String> ids) {
        var result = new HashMap<String,View>();
        new NamedParameterJdbcTemplate(jdbc).query("""
            select h.order_id, h.current_id, jsonb_array_length(r.body->'objects') as object_count,
                   count(distinct a.service_id) as catalog_count, count(*) as app_count,
                   count(distinct a.custom_request_id) as request_count,
                   array_agg(distinct coalesce(
                     r.service_snapshot->'applications'->a.application_id::text->'service'->>'nameVi',
                     q.request->>'name') order by coalesce(
                     r.service_snapshot->'applications'->a.application_id::text->'service'->>'nameVi',
                     q.request->>'name')) as names
            from order_scope_heads h
            join order_scope_revisions r on r.id=h.current_id and r.order_id=h.order_id
            join order_object_services a on a.revision_id=h.current_id and a.order_id=h.order_id
            left join order_custom_service_requests q on q.revision_id=a.revision_id and q.request_id=a.custom_request_id
            where h.order_id in (:ids) and r.fingerprint_version=2
            group by h.order_id,h.current_id,r.id
            """, Map.of("ids",ids), rs -> {
                var names = Arrays.stream((String[])rs.getArray("names").getArray())
                    .filter(Objects::nonNull).toList();
                result.put(rs.getString("order_id"), new View(rs.getObject("current_id", UUID.class),
                    new OrderServiceSummary(Model.OBJECT_SERVICES,rs.getInt("object_count"),
                        rs.getInt("catalog_count"),rs.getInt("app_count"),rs.getInt("request_count"),names,null)));
            });
        return result;
    }
}
