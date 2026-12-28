package com.ondemandmonitoring.finance.service.impl;

import com.ondemandmonitoring.mission.dto.response.ChecklistExecutionResponse;
import com.ondemandmonitoring.mission.dto.response.MissionResponse;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.dto.response.CustomerOrderChecklistItemResponse;
import com.ondemandmonitoring.order.dto.response.OrderChecklistItemResponse;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.objectservice.OrderServiceReader;
import com.ondemandmonitoring.pricing.enums.TerrainType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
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

    private static final double EARTH_RADIUS_M = 6_371_008.8d;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate db;

    public record ObjectRef(UUID objectId, String objectName) {}

    public record CustomerRequestSpec(
            String description,
            List<String> expectedOutputs,
            String angles,
            String focusLocation,
            Integer videoDurationSeconds) {
        public CustomerRequestSpec(String description, List<String> expectedOutputs) {
            this(description, expectedOutputs, null, null, null);
        }
    }

    public record ObjectPricingMeta(BigDecimal areaM2, TerrainType terrainType, String serviceCode) {}

    public record Context(
            Map<UUID, String> objectNames,
            Map<String, UUID> customItemObjectIds,
            Map<String, CustomerRequestSpec> customRequestsByItemId,
            Map<UUID, CustomerRequestSpec> selectedSpecsByItemKey) {
        static final Context EMPTY = new Context(Map.of(), Map.of(), Map.of(), Map.of());

        public Context(
                Map<UUID, String> objectNames,
                Map<String, UUID> customItemObjectIds,
                Map<String, CustomerRequestSpec> customRequestsByItemId) {
            this(objectNames, customItemObjectIds, customRequestsByItemId, Map.of());
        }
    }

    public Context syncAndResolve(Order order, boolean write) {
        if (!OrderServiceReader.multiple(order) && order.getService() != null) {
            return Context.EMPTY;
        }
        long rev = order.getChecklistRevision() == 0 ? 1 : order.getChecklistRevision();
        var revisions = db.queryForList("""
                select r.scope_revision_id, r.snapshot::text as snapshot,
                       sr.service_snapshot::text as service_snapshot
                from order_checklist_revisions r
                left join order_scope_revisions sr on sr.id = r.scope_revision_id
                where r.order_id = ? and r.revision = ?
                """, order.getId(), rev);
        if (revisions.isEmpty()) {
            return Context.EMPTY;
        }
        UUID scopeId = (UUID) revisions.getFirst().get("scope_revision_id");
        String rawSnapshot = (String) revisions.getFirst().get("snapshot");
        String rawServiceSnapshot = (String) revisions.getFirst().get("service_snapshot");
        if (scopeId == null || rawSnapshot == null) {
            return Context.EMPTY;
        }

        Map<UUID, String> serviceCodesByApplicationId = resolveApplicationServiceCodes(rawServiceSnapshot);
        Map<UUID, String> defaultServiceByObjectId = new LinkedHashMap<>();
        try {
            db.query("""
                    select object_id, application_id
                    from order_object_services
                    where revision_id = ?
                    """, rs -> {
                UUID objId = rs.getObject("object_id", UUID.class);
                UUID appId = rs.getObject("application_id", UUID.class);
                if (objId != null && appId != null && serviceCodesByApplicationId.containsKey(appId)) {
                    defaultServiceByObjectId.putIfAbsent(objId, serviceCodesByApplicationId.get(appId));
                }
            }, scopeId);
        } catch (Exception ignored) {
            // Backward compatibility when scope/service tables are absent in minimal test schemas.
        }

        Map<UUID, String> objectNames = new LinkedHashMap<>();
        Map<UUID, ObjectPricingMeta> objectMeta = new LinkedHashMap<>();
        db.query("""
                select object_id,
                       item->>'name' as name,
                       item->>'typeCode' as type_code,
                       item->'geometry'::text as geom_json
                from order_monitoring_object_versions
                where revision_id = ?
                order by sort_index asc
                """, rs -> {
            UUID id = rs.getObject("object_id", UUID.class);
            if (id != null) {
                objectNames.put(id, rs.getString("name"));
                BigDecimal areaM2 = measureGeoJsonSquareMeters(rs.getString("geom_json"));
                TerrainType terrain = resolveTerrainFromTypeCode(rs.getString("type_code"));
                objectMeta.put(id, new ObjectPricingMeta(areaM2, terrain, defaultServiceByObjectId.get(id)));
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
        Map<UUID, CustomerRequestSpec> selectedSpecsByItemKey = new LinkedHashMap<>();
        Map<UUID, String> focusAreasByAppId = resolveApplicationFocusAreas(doc);
        if (write) {
            syncSelectedMediaCountsAndDescriptions(order.getId(), rev, doc);
        }
        resolveSelectedRequestSpecs(doc, focusAreasByAppId, selectedSpecsByItemKey);
        projectCustomWorkRequests(
                order.getId(),
                rev,
                scopeId,
                doc,
                objectMeta,
                serviceCodesByApplicationId,
                focusAreasByAppId,
                customItemObjectIds,
                customRequestsByItemId,
                write);
        if (write) {
            backfillObjectPricingSnapshots(order.getId(), rev, objectMeta, customItemObjectIds);
        }
        return new Context(objectNames, customItemObjectIds, customRequestsByItemId, selectedSpecsByItemKey);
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
            if (spec == null && item.getItemKey() != null) {
                spec = ctx.selectedSpecsByItemKey().get(item.getItemKey());
            }
            if (spec != null) {
                if (spec.description() != null) {
                    response.setCustomerRequestDescription(spec.description());
                }
                if (spec.expectedOutputs() != null && !spec.expectedOutputs().isEmpty()) {
                    response.setCustomerExpectedOutputs(spec.expectedOutputs());
                }
                if (spec.angles() != null) {
                    response.setCustomerAngles(spec.angles());
                }
                if (spec.focusLocation() != null) {
                    response.setCustomerFocusLocation(spec.focusLocation());
                }
                if (spec.videoDurationSeconds() != null && spec.videoDurationSeconds() > 0) {
                    response.setRequestedVideoDurationSeconds(spec.videoDurationSeconds());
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
        final UUID resolvedScopeId = scopeId;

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
            String description = blankToNull(node.path("description").asText(null));
            Integer estimatedHeightM = extractEstimatedHeightM(node.path("answers").path("HEIGHT"));
            List<String> referencePhotoUrls = extractReferencePhotoUrls(
                    order.getId(), resolvedScopeId, node.path("referenceIds"));
            result.add(new MissionResponse.MissionMonitoringObjectResponse(
                    objectId.toString(),
                    name,
                    typeCode,
                    geometry,
                    objItems.size(),
                    images,
                    videos,
                    description,
                    estimatedHeightM,
                    referencePhotoUrls));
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
            UUID scopeId,
            JsonNode doc,
            Map<UUID, ObjectPricingMeta> objectMeta,
            Map<UUID, String> serviceCodesByApplicationId,
            Map<UUID, String> focusAreasByAppId,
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
            UUID applicationId = null;
            JsonNode targets = orig.path("targets");
            if (targets.isArray() && !targets.isEmpty()) {
                String objText = blankToNull(targets.get(0).path("objectId").asText(null));
                if (objText != null) {
                    objectId = UUID.fromString(objText);
                }
                String appText = blankToNull(targets.get(0).path("applicationId").asText(null));
                if (appText != null) {
                    applicationId = UUID.fromString(appText);
                }
            }
            if (objectId != null) {
                customItemObjectIds.put(rowId, objectId);
            }
            String rawDesc = blankToNull(orig.path("description").asText(null));
            String angles = blankToNull(orig.path("angles").asText(null));
            String location = blankToNull(orig.path("location").asText(null));
            if (location == null && applicationId != null) {
                location = focusAreasByAppId.get(applicationId);
            }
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
            customRequestsByItemId.put(
                    rowId,
                    new CustomerRequestSpec(
                            truncate(rawDesc, 4000),
                            outputs,
                            truncate(angles, 500),
                            truncate(location, 500),
                            seconds > 0 ? Integer.valueOf(seconds) : null));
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
            ObjectPricingMeta meta = objectId == null ? null : objectMeta.get(objectId);
            String serviceCode = applicationId != null && serviceCodesByApplicationId.containsKey(applicationId)
                    ? serviceCodesByApplicationId.get(applicationId)
                    : (meta != null ? meta.serviceCode() : null);
            BigDecimal objectAreaM2 = meta == null ? null : meta.areaM2();
            String terrainType = meta == null || meta.terrainType() == null
                    ? TerrainType.FLAT.name()
                    : meta.terrainType().name();

            UUID itemScopeId = objectId != null ? scopeId : null;
            UUID itemKey = objectId != null
                    ? UUID.nameUUIDFromBytes(("obj-cust:" + rev + ":" + requestId).getBytes(StandardCharsets.UTF_8))
                    : null;

            // Keep customer-written request separate from Manager-authored operational guidance
            // (custom_guidance starts null at version 0 until the Manager composes/confirms it).
            db.update("""
                    insert into order_checklist_items(
                        id, order_id, checklist_revision, scope_revision_id, object_id, item_key, content,
                        description_snapshot, execution_steps_snapshot,
                        input_requirements_snapshot, expected_outputs_snapshot,
                        image_assessment_criteria_snapshot, custom_guidance, guidance_version,
                        display_order, source_type, review_status, difficulty_snapshot,
                        evidence_policy_version, minimum_evidence_count, required_evidence_type,
                        minimum_image_count, minimum_video_count,
                        pricing_snapshot_version, base_price_snapshot, pricing_profile_snapshot,
                        included_image_count_snapshot, included_video_count_snapshot,
                        requested_image_count, requested_video_count,
                        area_pricing_enabled_snapshot, length_pricing_enabled_snapshot, altitude_pricing_enabled_snapshot,
                        included_area_ha_snapshot, included_length_km_snapshot, included_altitude_m_snapshot,
                        service_code_snapshot, object_area_m2_snapshot, terrain_type_snapshot,
                        manager_quote_required, pricing_status, assignment_status,
                        created_at, version
                    ) values (
                        ?, ?, ?, ?, ?, ?, ?,
                        ?, null,
                        ?, ?,
                        '[]'::jsonb, null, 0,
                        ?, ?, 'PENDING', 'BASIC',
                        3, ?, ?,
                        ?, ?,
                        1, 0, 'GENERIC_CUSTOMER_ADDED',
                        0, 0,
                        ?, ?,
                        false, false, false,
                        0, 0, 0,
                        ?, ?, ?,
                        true, 'NEEDS_MANAGER_REVIEW', 'UNASSIGNED',
                        now(), 0
                    )
                    """,
                    rowId, orderId, rev, itemScopeId, objectId, itemKey, name,
                    desc,
                    inputsText, expectedText,
                    nextDisplayOrder++, OrderChecklistSourceType.CUSTOMER_CUSTOM.name(),
                    minEvidence, reqType,
                    images, videos,
                    images, videos,
                    truncate(serviceCode, 60), objectAreaM2, terrainType);
        }
    }

    private void backfillObjectPricingSnapshots(
            String orderId,
            long rev,
            Map<UUID, ObjectPricingMeta> objectMeta,
            Map<String, UUID> customItemObjectIds) {
        for (var entry : customItemObjectIds.entrySet()) {
            db.update("""
                    update order_checklist_items
                    set pricing_profile_snapshot = coalesce(pricing_profile_snapshot, 'GENERIC_CUSTOMER_ADDED')
                    where id = ? and order_id = ? and checklist_revision = ?
                      and pricing_profile_snapshot is null
                    """, entry.getKey(), orderId, rev);
        }
        for (var entry : objectMeta.entrySet()) {
            ObjectPricingMeta meta = entry.getValue();
            if (meta == null) continue;
            db.update("""
                    update order_checklist_items
                    set service_code_snapshot = coalesce(service_code_snapshot, ?),
                        object_area_m2_snapshot = coalesce(object_area_m2_snapshot, ?),
                        terrain_type_snapshot = coalesce(terrain_type_snapshot, ?)
                    where order_id = ? and checklist_revision = ? and object_id = ?
                      and (service_code_snapshot is null or object_area_m2_snapshot is null or terrain_type_snapshot is null)
                    """,
                    truncate(meta.serviceCode(), 60),
                    meta.areaM2(),
                    meta.terrainType() == null ? TerrainType.FLAT.name() : meta.terrainType().name(),
                    orderId,
                    rev,
                    entry.getKey());
        }
    }

    private static Map<UUID, String> resolveApplicationServiceCodes(String rawServiceSnapshot) {
        Map<UUID, String> result = new LinkedHashMap<>();
        if (rawServiceSnapshot == null || rawServiceSnapshot.isBlank()) {
            return result;
        }
        try {
            JsonNode root = JSON.readTree(rawServiceSnapshot);
            JsonNode apps = root.path("applications");
            if (apps.isObject()) {
                for (var entry : apps.properties()) {
                    try {
                        UUID appId = UUID.fromString(entry.getKey());
                        JsonNode serviceNode = entry.getValue().path("service");
                        String code = blankToNull(serviceNode.path("code").asText(null));
                        if (code == null) {
                            code = blankToNull(serviceNode.path("nameEn").asText(null));
                        }
                        if (code == null) {
                            code = blankToNull(serviceNode.path("nameVi").asText(null));
                        }
                        if (code != null) {
                            result.put(appId, code);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public static TerrainType resolveTerrainFromTypeCode(String typeCode) {
        if (typeCode == null || typeCode.isBlank()) {
            return TerrainType.FLAT;
        }
        String normalized = typeCode.trim().toUpperCase(Locale.ROOT);
        if (normalized.contains("FOREST") || normalized.contains("MOUNTAIN") || normalized.contains("HILL")
                || normalized.contains("TREE") || normalized.contains("GREEN_SPACE")) {
            return TerrainType.FOREST_MOUNTAIN;
        }
        if (normalized.contains("WATER") || normalized.contains("DAM") || normalized.contains("RESERVOIR")
                || normalized.contains("SOLAR") || normalized.contains("POWER") || normalized.contains("LINE")
                || normalized.contains("INFRASTRUCTURE")) {
            return TerrainType.HIGH_VOLTAGE_WATER;
        }
        if (normalized.contains("BUILDING") || normalized.contains("CONSTRUCTION") || normalized.contains("HOUSE")
                || normalized.contains("INDUSTRIAL") || normalized.contains("URBAN") || normalized.contains("FACTORY")
                || normalized.contains("SPORTS") || normalized.contains("PARKING")) {
            return TerrainType.URBAN_OBSTACLE;
        }
        return TerrainType.FLAT;
    }

    public static BigDecimal measureGeoJsonSquareMeters(String geomJson) {
        if (geomJson == null || geomJson.isBlank()) {
            return null;
        }
        try {
            JsonNode geom = JSON.readTree(geomJson);
            String type = geom.path("type").asText("");
            JsonNode coords = geom.path("coordinates");
            double area = 0d;
            if ("Polygon".equalsIgnoreCase(type) && coords.isArray() && !coords.isEmpty()) {
                area = measureRingSquareMeters(coords.get(0));
            } else if ("MultiPolygon".equalsIgnoreCase(type) && coords.isArray()) {
                for (JsonNode poly : coords) {
                    if (poly.isArray() && !poly.isEmpty()) {
                        area += measureRingSquareMeters(poly.get(0));
                    }
                }
            }
            if (area <= 0d) {
                return null;
            }
            return BigDecimal.valueOf(area).setScale(3, RoundingMode.HALF_UP);
        } catch (Exception ex) {
            return null;
        }
    }

    private static double measureRingSquareMeters(JsonNode ring) {
        if (ring == null || !ring.isArray() || ring.size() < 3) {
            return 0d;
        }
        List<double[]> pts = new ArrayList<>(ring.size() + 1);
        for (JsonNode point : ring) {
            if (point.isArray() && point.size() >= 2) {
                pts.add(new double[] {point.get(0).asDouble(), point.get(1).asDouble()});
            }
        }
        if (pts.size() < 3) {
            return 0d;
        }
        double[] first = pts.getFirst();
        double[] last = pts.getLast();
        if (first[0] != last[0] || first[1] != last[1]) {
            pts.add(first);
        }
        double spherical = 0d;
        for (int i = 0; i < pts.size() - 1; i++) {
            double lonDelta = Math.toRadians(pts.get(i + 1)[0] - pts.get(i)[0]);
            double lat1 = Math.toRadians(pts.get(i)[1]);
            double lat2 = Math.toRadians(pts.get(i + 1)[1]);
            spherical += lonDelta * (2d + Math.sin(lat1) + Math.sin(lat2));
        }
        return Math.abs(spherical * EARTH_RADIUS_M * EARTH_RADIUS_M / 2d);
    }

    private static Map<UUID, String> resolveApplicationFocusAreas(JsonNode doc) {
        Map<UUID, String> result = new LinkedHashMap<>();
        JsonNode apps = doc.path("serviceApplications");
        if (!apps.isArray()) {
            return result;
        }
        for (JsonNode app : apps) {
            String appText = blankToNull(app.path("applicationId").asText(null));
            String focus = blankToNull(app.path("focusArea").asText(null));
            if (appText != null && focus != null) {
                try {
                    result.put(UUID.fromString(appText), focus);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return result;
    }

    private void resolveSelectedRequestSpecs(
            JsonNode doc,
            Map<UUID, String> focusAreasByAppId,
            Map<UUID, CustomerRequestSpec> out) {
        JsonNode tasks = doc.path("preview").path("tasks");
        JsonNode metas = doc.path("checklists");
        if (!tasks.isArray() || !metas.isArray()) {
            return;
        }
        int limit = Math.min(tasks.size(), metas.size());
        for (int i = 0; i < limit; i++) {
            JsonNode task = tasks.get(i);
            JsonNode meta = metas.get(i);
            String itemKeyText = blankToNull(meta.path("itemKey").asText(null));
            if (itemKeyText == null) continue;
            UUID itemKey;
            try {
                itemKey = UUID.fromString(itemKeyText);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            String desc = blankToNull(task.path("descriptionVi").asText(null));
            String acceptance = blankToNull(task.path("acceptanceVi").asText(null));
            String overrideNotes = blankToNull(meta.path("overrides").path("notes").asText(null));
            List<String> sourceNotes = new ArrayList<>();
            String focusLocation = null;
            JsonNode sources = task.path("sources");
            if (sources.isArray()) {
                for (JsonNode src : sources) {
                    if (!src.path("selected").asBoolean(false)) continue;
                    String note = blankToNull(src.path("notes").asText(null));
                    if (note != null && !sourceNotes.contains(note)) {
                        sourceNotes.add(note);
                    }
                    if (focusLocation == null) {
                        String appText = blankToNull(src.path("applicationId").asText(null));
                        if (appText != null) {
                            try {
                                focusLocation = focusAreasByAppId.get(UUID.fromString(appText));
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                }
            }
            if (overrideNotes != null && !sourceNotes.contains(overrideNotes)) {
                sourceNotes.add(overrideNotes);
            }
            if (!sourceNotes.isEmpty()) {
                String joinedNotes = String.join(" · ", sourceNotes);
                if (desc == null || (acceptance != null && desc.strip().equals(acceptance.strip()))) {
                    desc = joinedNotes;
                } else if (!desc.contains(joinedNotes)) {
                    desc = desc + " · " + joinedNotes;
                }
            }
            LinkedHashSet<String> angleSet = new LinkedHashSet<>();
            JsonNode groups = task.path("evidence").path("groups");
            if (groups.isArray()) {
                for (JsonNode grp : groups) {
                    JsonNode anglesNode = grp.path("angles");
                    if (anglesNode.isArray()) {
                        for (JsonNode angle : anglesNode) {
                            String val = blankToNull(angle.asText(null));
                            if (val != null) angleSet.add(val);
                        }
                    }
                }
            }
            String angles = angleSet.isEmpty() ? null : String.join(", ", angleSet);
            int videos = Math.max(0, task.path("evidence").path("totals").path("videos").asInt(0));
            int totalSeconds = Math.max(0, task.path("evidence").path("totals").path("seconds").asInt(0));
            int overrideSec = Math.max(0, meta.path("overrides").path("durationSeconds").path("value").asInt(0));
            Integer durationSec = null;
            if (overrideSec > 0) {
                durationSec = overrideSec;
            } else if (videos > 0 && totalSeconds > 0) {
                durationSec = Math.round((float) totalSeconds / videos);
            }
            List<String> outputs = acceptance != null ? List.of(acceptance) : List.of();
            out.put(itemKey, new CustomerRequestSpec(
                    truncate(desc, 4000),
                    outputs,
                    truncate(angles, 500),
                    truncate(focusLocation, 500),
                    durationSec));
        }
    }

    private static Integer extractEstimatedHeightM(JsonNode heightAnswer) {
        if (heightAnswer == null || heightAnswer.isMissingNode() || heightAnswer.isNull()) {
            return null;
        }
        if (heightAnswer.path("unknown").asBoolean(false)) {
            return null;
        }
        JsonNode val = heightAnswer.path("value");
        if (!val.isNumber()) {
            return null;
        }
        double meters = val.asDouble();
        if (!Double.isFinite(meters) || meters <= 0d) {
            return null;
        }
        return (int) Math.round(meters);
    }

    private static List<String> extractReferencePhotoUrls(String orderId, UUID scopeId, JsonNode referenceIdsNode) {
        if (orderId == null || scopeId == null || referenceIdsNode == null || !referenceIdsNode.isArray()) {
            return List.of();
        }
        List<String> urls = new ArrayList<>();
        for (JsonNode ref : referenceIdsNode) {
            String rawId = blankToNull(ref.asText(null));
            if (rawId == null) continue;
            try {
                UUID fileId = UUID.fromString(rawId);
                urls.add("/api/orders/" + orderId + "/scope-revisions/" + scopeId + "/references/" + fileId);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return List.copyOf(urls);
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
