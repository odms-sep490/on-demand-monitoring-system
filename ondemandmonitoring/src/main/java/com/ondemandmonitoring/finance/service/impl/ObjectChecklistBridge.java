package com.ondemandmonitoring.finance.service.impl;

import com.ondemandmonitoring.mission.dto.response.ChecklistExecutionResponse;
import com.ondemandmonitoring.mission.dto.response.MissionResponse;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.dto.response.CustomerOrderChecklistItemResponse;
import com.ondemandmonitoring.order.dto.response.OrderChecklistItemResponse;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.objectservice.OrderServiceReader;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bridges OBJECT_SERVICES / OBJECT_BASED checklist projections (suggested tasks +
 * customer-authored custom work items) into OrderChecklistItem rows and enriches
 * manager pricing review responses with monitoring-object names.
 */
@Component
@RequiredArgsConstructor
public class ObjectChecklistBridge {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate db;

    public record ObjectRef(UUID objectId, String objectName) {}

    public record CustomerRequestSpec(String description, List<String> expectedOutputs) {}

    public record Context(
            Map<UUID, String> objectNames,
            Map<String, UUID> customItemObjectIds,
            Map<String, CustomerRequestSpec> customRequestsByItemId) {
        static final Context EMPTY = new Context(Map.of(), Map.of(), Map.of());
    }

    public Context syncAndResolve(Order order, boolean write) {
        if (!OrderServiceReader.multiple(order) && order.getService() != null) {
            return Context.EMPTY;
        }
        long rev = order.getChecklistRevision() == 0 ? 1 : order.getChecklistRevision();
        var revisions = db.queryForList("""
                select scope_revision_id, snapshot::text as snapshot
                from order_checklist_revisions
                where order_id = ? and revision = ?
                """, order.getId(), rev);
        if (revisions.isEmpty()) {
            return Context.EMPTY;
        }
        UUID scopeId = (UUID) revisions.getFirst().get("scope_revision_id");
        String rawSnapshot = (String) revisions.getFirst().get("snapshot");
        if (scopeId == null || rawSnapshot == null) {
            return Context.EMPTY;
        }

        Map<UUID, String> objectNames = new LinkedHashMap<>();
        db.query("""
                select object_id, item->>'name' as name
                from order_monitoring_object_versions
                where revision_id = ?
                order by sort_index asc
                """, rs -> {
            UUID id = rs.getObject("object_id", UUID.class);
            if (id != null) {
                objectNames.put(id, rs.getString("name"));
            }
        }, scopeId);

        JsonNode doc;
        try {
            doc = JSON.readTree(rawSnapshot);
        } catch (Exception ex) {
            return new Context(objectNames, Map.of(), Map.of());
        }

        Map<String, UUID> customItemObjectIds = new LinkedHashMap<>();
        Map<String, CustomerRequestSpec> customRequestsByItemId = new LinkedHashMap<>();
        if (write) {
            syncSelectedMediaCountsAndDescriptions(order.getId(), rev, doc);
        }
        projectCustomWorkRequests(order.getId(), rev, doc, customItemObjectIds, customRequestsByItemId, write);
        return new Context(objectNames, customItemObjectIds, customRequestsByItemId);
    }

    public void enrich(OrderChecklistItemResponse response, Context ctx) {
        if (response == null || ctx == null) {
            return;
        }
        UUID objectId = resolveObjectId(response.getId(), response.getObjectId(), ctx);
        if (objectId != null) {
            response.setObjectId(objectId);
            response.setObjectName(ctx.objectNames().get(objectId));
        }
        CustomerRequestSpec spec = response.getId() == null ? null : ctx.customRequestsByItemId().get(response.getId());
        if (spec != null) {
            if (spec.description() != null) {
                response.setCustomerRequestDescription(spec.description());
            }
            if (spec.expectedOutputs() != null && !spec.expectedOutputs().isEmpty()) {
                response.setCustomerExpectedOutputs(spec.expectedOutputs());
            }
        }
        response.setCustomerExpectedOutputs(dedupExpectedOutputs(
                response.getCustomerRequestDescription(), response.getCustomerExpectedOutputs()));
    }

    public void enrichCustomer(CustomerOrderChecklistItemResponse response, Context ctx) {
        if (response == null || ctx == null) {
            return;
        }
        UUID objectId = resolveObjectId(response.getId(), response.getObjectId(), ctx);
        if (objectId != null) {
            response.setObjectId(objectId);
            response.setObjectName(ctx.objectNames().get(objectId));
        }
        CustomerRequestSpec spec = response.getId() == null ? null : ctx.customRequestsByItemId().get(response.getId());
        if (spec != null) {
            if (spec.description() != null) {
                response.setCustomerRequestDescription(spec.description());
            }
            if (spec.expectedOutputs() != null && !spec.expectedOutputs().isEmpty()) {
                response.setCustomerExpectedOutputs(spec.expectedOutputs());
            }
        }
        response.setCustomerExpectedOutputs(dedupExpectedOutputs(
                response.getCustomerRequestDescription(), response.getCustomerExpectedOutputs()));
    }

    public void enrichExecution(ChecklistExecutionResponse response, OrderChecklistItem item, Context ctx) {
        if (response == null || item == null) {
            return;
        }
        if (ctx != null) {
            UUID objectId = resolveObjectId(item.getId(), response.getObjectId() != null ? response.getObjectId() : item.getObjectId(), ctx);
            if (objectId != null) {
                response.setObjectId(objectId);
                response.setObjectName(ctx.objectNames().get(objectId));
            }
            CustomerRequestSpec spec = item.getId() == null ? null : ctx.customRequestsByItemId().get(item.getId());
            if (spec != null) {
                if (spec.description() != null && (response.getCustomerRequestDescription() == null || response.getCustomerRequestDescription().isBlank())) {
                    response.setCustomerRequestDescription(spec.description());
                }
                if (spec.expectedOutputs() != null && !spec.expectedOutputs().isEmpty()
                        && (response.getCustomerExpectedOutputs() == null || response.getCustomerExpectedOutputs().isEmpty())) {
                    response.setCustomerExpectedOutputs(spec.expectedOutputs());
                }
            }
        }
        response.setCustomerExpectedOutputs(dedupExpectedOutputs(
                response.getCustomerRequestDescription(), response.getCustomerExpectedOutputs()));
    }

    @SuppressWarnings("unchecked")
    public List<MissionResponse.MissionMonitoringObjectResponse> resolveMissionObjects(
            Order order,
            List<OrderChecklistItem> assignedItems) {
        if (order == null || !OrderServiceReader.multiple(order) || assignedItems == null || assignedItems.isEmpty()) {
            return List.of();
        }
        long rev = order.getChecklistRevision() == 0 ? 1 : order.getChecklistRevision();
        var revisions = db.queryForList("""
                select scope_revision_id
                from order_checklist_revisions
                where order_id = ? and revision = ?
                """, order.getId(), rev);
        UUID scopeId = revisions.isEmpty() ? null : (UUID) revisions.getFirst().get("scope_revision_id");
        if (scopeId == null) {
            var heads = db.queryForList("""
                    select current_id from order_scope_heads where order_id = ?
                    """, order.getId());
            if (!heads.isEmpty()) {
                scopeId = (UUID) heads.getFirst().get("current_id");
            }
        }
        if (scopeId == null) {
            return List.of();
        }

        Context ctx = syncAndResolve(order, false);
        Map<UUID, List<OrderChecklistItem>> itemsByObject = new LinkedHashMap<>();
        for (OrderChecklistItem item : assignedItems) {
            if (item == null) continue;
            UUID objId = resolveObjectId(item.getId(), item.getObjectId(), ctx);
            if (objId != null) {
                itemsByObject.computeIfAbsent(objId, k -> new ArrayList<>()).add(item);
            }
        }
        if (itemsByObject.isEmpty()) {
            return List.of();
        }

        List<MissionResponse.MissionMonitoringObjectResponse> result = new ArrayList<>();
        db.query("""
                select object_id, item::text as item_json
                from order_monitoring_object_versions
                where revision_id = ?
                order by sort_index asc
                """, rs -> {
            UUID objectId = rs.getObject("object_id", UUID.class);
            List<OrderChecklistItem> objItems = objectId == null ? null : itemsByObject.get(objectId);
            if (objectId == null || objItems == null || objItems.isEmpty()) {
                return;
            }
            String itemJson = rs.getString("item_json");
            JsonNode node;
            try {
                node = JSON.readTree(itemJson);
            } catch (Exception ex) {
                return;
            }
            String name = blankToNull(node.path("name").asText(null));
            if (name == null) {
                name = ctx.objectNames().getOrDefault(objectId, "Đối tượng giám sát");
            }
            String typeCode = blankToNull(node.path("typeCode").asText(null));
            Map<String, Object> geometry = null;
            JsonNode geomNode = node.get("geometry");
            if (geomNode != null && !geomNode.isNull()) {
                try {
                    geometry = JSON.treeToValue(geomNode, Map.class);
                } catch (Exception ignored) {
                    geometry = null;
                }
            }
            int images = 0;
            int videos = 0;
            for (OrderChecklistItem item : objItems) {
                images += Math.max(item.getMinimumImageCount(), item.getRequestedImageCount());
                videos += Math.max(item.getMinimumVideoCount(), item.getRequestedVideoCount());
            }
            result.add(new MissionResponse.MissionMonitoringObjectResponse(
                    objectId.toString(),
                    name,
                    typeCode,
                    geometry,
                    objItems.size(),
                    images,
                    videos));
        }, scopeId);
        return List.copyOf(result);
    }

    public ObjectRef resolveObjectRef(OrderChecklistItem item, Context ctx) {
        if (item == null) {
            return null;
        }
        UUID objUuid = resolveObjectId(item.getId(), item.getObjectId(), ctx);
        if (objUuid == null) {
            return null;
        }
        String objName = ctx == null ? null : ctx.objectNames().get(objUuid);
        return new ObjectRef(objUuid, objName);
    }

    public UUID resolveObjectId(String itemId, UUID currentObjectId, Context ctx) {
        if (currentObjectId != null) {
            return currentObjectId;
        }
        return itemId == null || ctx == null ? null : ctx.customItemObjectIds().get(itemId);
    }

    public List<String> dedupExpectedOutputs(String description, List<String> outputs) {
        if (description != null
                && outputs != null
                && outputs.size() == 1
                && description.strip().equals(outputs.getFirst().strip())) {
            return List.of();
        }
        return outputs;
    }

    private void syncSelectedMediaCountsAndDescriptions(String orderId, long rev, JsonNode doc) {
        db.update("""
                update order_checklist_items
                set requested_image_count = minimum_image_count,
                    requested_video_count = minimum_video_count
                where order_id = ? and checklist_revision = ?
                  and source_type = 'CUSTOMER_SELECTED'
                  and requested_image_count = 0 and requested_video_count = 0
                  and (minimum_image_count > 0 or minimum_video_count > 0)
                """, orderId, rev);

        JsonNode tasks = doc.path("preview").path("tasks");
        JsonNode metas = doc.path("checklists");
        if (!tasks.isArray() || !metas.isArray()) {
            return;
        }
        int limit = Math.min(tasks.size(), metas.size());
        for (int i = 0; i < limit; i++) {
            JsonNode task = tasks.get(i);
            JsonNode meta = metas.get(i);
            String itemKeyText = meta.path("itemKey").asText(null);
            if (itemKeyText == null) continue;
            UUID itemKey = UUID.fromString(itemKeyText);
            String desc = blankToNull(task.path("descriptionVi").asText(null));
            String acceptance = blankToNull(task.path("acceptanceVi").asText(null));
            String expectedJson = acceptance == null ? null : writeJson(List.of(acceptance));
            if (desc != null || expectedJson != null) {
                db.update("""
                        update order_checklist_items
                        set description_snapshot = coalesce(description_snapshot, ?),
                            expected_outputs_snapshot = coalesce(expected_outputs_snapshot, ?)
                        where order_id = ? and checklist_revision = ? and item_key = ?
                        """, desc, expectedJson, orderId, rev, itemKey);
            }
        }
    }

    private void projectCustomWorkRequests(
            String orderId,
            long rev,
            JsonNode doc,
            Map<String, UUID> customItemObjectIds,
            Map<String, CustomerRequestSpec> customRequestsByItemId,
            boolean write) {
        JsonNode requests = doc.path("checklistRequests");
        if (!requests.isArray()) {
            return;
        }
        Integer maxDisplay = write ? db.queryForObject("""
                select coalesce(max(display_order), -1)
                from order_checklist_items
                where order_id = ? and checklist_revision = ?
                """, Integer.class, orderId, rev) : null;
        int nextDisplayOrder = (maxDisplay == null ? -1 : maxDisplay) + 1;

        for (JsonNode wrapper : requests) {
            JsonNode orig = wrapper.path("original");
            if (!"WORK".equals(orig.path("kind").asText(""))) {
                continue;
            }
            String requestId = blankToNull(orig.path("requestId").asText(null));
            if (requestId == null) {
                continue;
            }
            String rowId = "obj-cust:" + rev + ":" + requestId;
            UUID objectId = null;
            JsonNode targets = orig.path("targets");
            if (targets.isArray() && !targets.isEmpty()) {
                String objText = blankToNull(targets.get(0).path("objectId").asText(null));
                if (objText != null) {
                    objectId = UUID.fromString(objText);
                }
            }
            if (objectId != null) {
                customItemObjectIds.put(rowId, objectId);
            }
            String rawDesc = blankToNull(orig.path("description").asText(null));
            String angles = blankToNull(orig.path("angles").asText(null));
            String location = blankToNull(orig.path("location").asText(null));
            int seconds = Math.max(0, orig.path("seconds").asInt(0));
            StringBuilder descBuilder = new StringBuilder();
            if (rawDesc != null) descBuilder.append(rawDesc);
            if (angles != null && (rawDesc == null || !rawDesc.contains(angles))) {
                if (!descBuilder.isEmpty()) descBuilder.append(" · ");
                descBuilder.append("Góc chụp: ").append(angles);
            }
            if (location != null && (rawDesc == null || !rawDesc.contains(location))) {
                if (!descBuilder.isEmpty()) descBuilder.append(" · ");
                descBuilder.append("Vị trí: ").append(location);
            }
            if (seconds > 0) {
                if (!descBuilder.isEmpty()) descBuilder.append(" · ");
                descBuilder.append("Thời lượng video: ").append(seconds).append(" giây");
            }
            String desc = truncate(blankToNull(descBuilder.toString()), 4000);
            String expected = truncate(blankToNull(orig.path("expectedResult").asText(null)), 500);
            List<String> outputs = expected != null ? List.of(expected) : List.of();
            customRequestsByItemId.put(rowId, new CustomerRequestSpec(desc, outputs));
            if (!write) {
                continue;
            }
            Integer exists = db.queryForObject(
                    "select count(*) from order_checklist_items where id = ?", Integer.class, rowId);
            if (exists != null && exists > 0) {
                continue;
            }
            String name = truncate(blankToNull(orig.path("name").asText(null)), 500);
            if (name == null) {
                name = "Hạng mục tùy chỉnh";
            }
            int images = Math.max(0, orig.path("images").asInt(0));
            int videos = Math.max(0, orig.path("videos").asInt(0));
            int minEvidence = Math.max(1, images + videos);
            String reqType = images == 0 && videos > 0
                    ? "VIDEO"
                    : (videos == 0 ? "IMAGE" : "IMAGE_AND_VIDEO");

            List<String> inputReqs = new ArrayList<>();
            if (images > 0) inputReqs.add(images + " ảnh");
            if (videos > 0) inputReqs.add(seconds > 0 ? videos + " video (" + seconds + "s)" : videos + " video");
            if (inputReqs.isEmpty()) inputReqs.add("Theo yêu cầu đơn");

            String expectedText = outputs.isEmpty() ? null : writeJson(outputs);
            String inputsText = writeJson(inputReqs);

            // Keep customer-written request separate from Manager-authored operational guidance
            // (custom_guidance starts null at version 0 until the Manager composes/confirms it).
            db.update("""
                    insert into order_checklist_items(
                        id, order_id, checklist_revision, content,
                        description_snapshot, execution_steps_snapshot,
                        input_requirements_snapshot, expected_outputs_snapshot,
                        image_assessment_criteria_snapshot, custom_guidance, guidance_version,
                        display_order, source_type, review_status, difficulty_snapshot,
                        evidence_policy_version, minimum_evidence_count, required_evidence_type,
                        minimum_image_count, minimum_video_count,
                        pricing_snapshot_version, base_price_snapshot,
                        included_image_count_snapshot, included_video_count_snapshot,
                        requested_image_count, requested_video_count,
                        area_pricing_enabled_snapshot, length_pricing_enabled_snapshot, altitude_pricing_enabled_snapshot,
                        included_area_ha_snapshot, included_length_km_snapshot, included_altitude_m_snapshot,
                        manager_quote_required, pricing_status, assignment_status,
                        created_at, version
                    ) values (
                        ?, ?, ?, ?,
                        ?, null,
                        ?, ?,
                        '[]'::jsonb, null, 0,
                        ?, ?, 'PENDING', 'BASIC',
                        3, ?, ?,
                        ?, ?,
                        1, 0,
                        0, 0,
                        ?, ?,
                        false, false, false,
                        0, 0, 0,
                        true, 'NEEDS_MANAGER_REVIEW', 'UNASSIGNED',
                        now(), 0
                    )
                    """,
                    rowId, orderId, rev, name,
                    desc,
                    inputsText, expectedText,
                    nextDisplayOrder++, OrderChecklistSourceType.CUSTOMER_CUSTOM.name(),
                    minEvidence, reqType,
                    images, videos,
                    images, videos);
        }
    }

    private static String writeJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
