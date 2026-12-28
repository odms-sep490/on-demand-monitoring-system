package com.ondemandmonitoring.order.mapper;

import com.ondemandmonitoring.order.domain.ChecklistGuidanceContent;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.user.domain.User;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import static org.junit.jupiter.api.Assertions.*;

class OrderChecklistItemGuidanceMapperTest {
    private final OrderChecklistItemMapper mapper = Mappers.getMapper(OrderChecklistItemMapper.class);

    @Test void managerGetsCustomGuidanceWhileCustomerGetsOnlyMetadataWithoutDraftText() {
        var item = new OrderChecklistItem();
        item.setSourceType(OrderChecklistSourceType.CUSTOMER_CUSTOM);
        item.setCustomGuidance(ChecklistGuidanceContent.normalize("Custom", List.of("Fly"),
                List.of("Site access"), List.of("Photos")));
        item.setDescriptionSnapshot("Must never be used for custom");
        item.setGuidanceVersion(3);
        item.setGuidanceConfirmedVersion(3L);
        User manager = User.builder().fullName("Manager").build();
        manager.setId("manager-id");
        item.setGuidanceUpdatedBy(manager);
        item.setGuidanceUpdatedAt(Instant.parse("2026-10-30T00:00:00Z"));

        var internal = mapper.toResponse(item);
        var customer = mapper.toCustomerResponse(item);
        assertEquals("Custom", internal.getDescription());
        assertEquals(List.of("Fly"), internal.getExecutionSteps());
        assertEquals(List.of("Site access"), internal.getInputRequirements());
        assertEquals(List.of("Photos"), internal.getExpectedOutputs());
        assertNull(customer.getDescription());
        assertNull(customer.getExecutionSteps());
        assertNull(customer.getInputRequirements());
        assertNull(customer.getExpectedOutputs());
        assertEquals(3, internal.getGuidanceVersion());
        assertEquals(3, customer.getGuidanceVersion());
        assertEquals(3L, customer.getGuidanceConfirmedVersion());
        assertEquals("manager-id", internal.getGuidanceUpdatedById());
        assertEquals("manager-id", customer.getGuidanceUpdatedById());
        assertEquals(item.getGuidanceUpdatedAt(), customer.getGuidanceUpdatedAt());
        assertTrue(internal.isGuidanceReady());
        assertTrue(customer.isGuidanceReady());
        assertFalse(internal.isCanEditGuidance());
        assertFalse(customer.isCanEditGuidance());
        assertNull(internal.getGuidanceBlockedReason());

        item.setGuidanceConfirmedVersion(2L);
        assertFalse(mapper.toResponse(item).isGuidanceReady());
        item.setGuidanceConfirmedVersion(null);
        item.setCustomGuidance(ChecklistGuidanceContent.normalize(null));
        assertTrue(mapper.toCustomerResponse(item).isGuidanceReady());
    }

    @Test void catalogUsesImmutableSnapshotsAndCustomerItemsShareOptionalGuidanceRules() {
        var template = new OrderChecklistItem();
        template.setSourceType(OrderChecklistSourceType.SERVICE_TEMPLATE);
        template.setDescriptionSnapshot("Catalog");
        template.setExecutionStepsSnapshot(List.of("Catalog step"));
        template.setInputRequirementsSnapshot(List.of("Catalog input"));
        template.setExpectedOutputsSnapshot(List.of("Catalog output"));
        template.setCustomGuidance(ChecklistGuidanceContent.normalize("Ignored", null, null, null));
        var response = mapper.toResponse(template);
        assertEquals("Catalog", response.getDescription());
        assertEquals(List.of("Catalog step"), response.getExecutionSteps());
        assertEquals(List.of("Catalog input"), response.getInputRequirements());
        assertEquals(List.of("Catalog output"), response.getExpectedOutputs());
        assertEquals("Catalog", mapper.toCustomerResponse(template).getDescription());
        assertTrue(response.isGuidanceReady());

        for (var source : List.of(OrderChecklistSourceType.CUSTOMER_SELECTED,
                OrderChecklistSourceType.CUSTOMER_CUSTOM)) {
            var item = new OrderChecklistItem();
            item.setSourceType(source);
            item.setDescriptionSnapshot("Customer desc");
            item.setExpectedOutputsSnapshot(List.of("Customer output"));
            var mapped = mapper.toResponse(item);
            assertEquals("Customer desc", mapped.getCustomerRequestDescription());
            assertEquals(List.of("Customer output"), mapped.getCustomerExpectedOutputs());
            assertNull(mapped.getDescription());
            assertNull(mapped.getExecutionSteps());
            assertTrue(mapped.isGuidanceReady());
        }
    }
}
