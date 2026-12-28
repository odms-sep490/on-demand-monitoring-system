package com.ondemandmonitoring.finance.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.finance.domain.Quote;
import com.ondemandmonitoring.finance.domain.QuoteItem;
import com.ondemandmonitoring.finance.enums.QuoteItemType;
import com.ondemandmonitoring.finance.enums.QuoteStatus;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Model;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CustomerQuoteProjectionTest {
    @Test void managerAndCustomerReceiveTheSameFrozenGuidanceSnapshot() {
        Order order = new Order(); order.setId("order-1");
        Quote quote = new Quote(); quote.setOrder(order); quote.setTotalAmount(BigDecimal.TEN);
        var snapshot = new com.ondemandmonitoring.finance.dto.ChecklistGuidanceSnapshot(1,
                List.of(new com.ondemandmonitoring.finance.dto.ChecklistGuidanceSnapshot.Item("item-1", 2, 3,
                        "Approved scope", List.of("Inspect"), List.of("Access"), List.of("Photos"))));
        quote.setChecklistGuidanceSnapshot(snapshot);
        assertThat(FinanceMapper.quote(quote).checklistGuidanceSnapshot()).isEqualTo(snapshot);
        assertThat(FinanceMapper.customerQuote(quote).checklistGuidanceSnapshot()).isEqualTo(snapshot);
    }

    @Test void customerQuoteCollapsesInternalCalculationAndAdjustmentIntoFinalAdditionalPrice() throws Exception {
        Order order = new Order(); order.setId("order-1");
        OrderChecklistItem custom = new OrderChecklistItem();
        custom.setId("item-1"); custom.setContent("Inspect rear roof");
        custom.setSourceType(OrderChecklistSourceType.CUSTOMER_CUSTOM);
        custom.setSystemCalculatedPrice(new BigDecimal("880000"));
        custom.setFinalAmount(new BigDecimal("800000"));
        custom.setManagerPriceAdjustmentReason("Internal reason");

        Quote quote = new Quote(); quote.setId("quote-1"); quote.setOrder(order); quote.setQuoteVersion(1);
        quote.setStatus(QuoteStatus.APPROVED); quote.setTotalAmount(new BigDecimal("3000000"));
        QuoteItem system = line(quote, custom, QuoteItemType.MEDIA, "Internal system calculation", "880000", 0);
        QuoteItem adjustment = line(quote, custom, QuoteItemType.MANAGER_ADJUSTMENT, "Internal reason", "-80000", 1);
        quote.setItems(List.of(system, adjustment));

        var response = FinanceMapper.customerQuote(quote);
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(response);

        assertThat(response.estimatedBaseAmount()).isEqualByComparingTo("2200000");
        assertThat(response.approvedAdditionalServiceAmount()).isEqualByComparingTo("800000");
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(QuoteItemType.ADDITIONAL);
            assertThat(item.amount()).isEqualByComparingTo("800000");
        });
        assertThat(json).doesNotContain("880000", "-80000", "Internal reason", "systemCalculated",
                "difference", "riskFlags");
    }

    @Test void objectBasedCustomerQuotePreservesItemizedBoqAndObjectNamesWithoutLeakingAdjustments() throws Exception {
        UUID objId = UUID.randomUUID();
        Order order = new Order();
        order.setId("order-boq");
        order.setServiceModel(Model.OBJECT_SERVICES);

        OrderChecklistItem item = new OrderChecklistItem();
        item.setId("ci-1");
        item.setObjectId(objId);
        item.setContent("Chụp tổng quan đối tượng");
        item.setSourceType(OrderChecklistSourceType.CUSTOMER_SELECTED);
        item.setFinalAmount(new BigDecimal("350000"));

        Quote quote = new Quote();
        quote.setId("quote-boq");
        quote.setOrder(order);
        quote.setQuoteVersion(2);
        quote.setStatus(QuoteStatus.APPROVED);
        quote.setTotalAmount(new BigDecimal("500000"));

        QuoteItem base = line(quote, item, QuoteItemType.CHECKLIST, "Chụp tổng quan đối tượng · Giá cơ bản", "200000", 0);
        QuoteItem sensor = line(quote, item, QuoteItemType.RESOURCE, "Chụp tổng quan đối tượng · Cảm biến RTK", "80000", 1);
        QuoteItem adj = line(quote, item, QuoteItemType.MANAGER_ADJUSTMENT, "Internal secret delta", "70000", 2);
        QuoteItem dispatch = line(quote, null, QuoteItemType.RESOURCE, "Phí huy động đội bay", "150000", 3);
        quote.setItems(List.of(base, sensor, adj, dispatch));

        var response = FinanceMapper.customerQuote(quote, Map.of(objId, "Sân thể thao"));
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(response);

        assertThat(response.estimatedBaseAmount()).isEqualByComparingTo("150000");
        assertThat(response.approvedAdditionalServiceAmount()).isEqualByComparingTo("350000");
        assertThat(response.items()).hasSize(3);
        assertThat(response.items().get(0).objectName()).isEqualTo("Sân thể thao");
        assertThat(response.items().get(0).amount()).isEqualByComparingTo("270000");
        assertThat(response.items().get(1).amount()).isEqualByComparingTo("80000");
        assertThat(response.items().get(2).objectName()).isNull();
        assertThat(response.items().get(2).amount()).isEqualByComparingTo("150000");
        assertThat(json).doesNotContain("Internal secret delta", "MANAGER_ADJUSTMENT");
    }

    private QuoteItem line(Quote quote, OrderChecklistItem item, QuoteItemType type, String description,
            String amount, int order) {
        QuoteItem line = new QuoteItem(); line.setId("line-" + order); line.setQuote(quote);
        line.setOrderChecklistItem(item); line.setType(type); line.setDescription(description);
        line.setQuantity(BigDecimal.ONE); line.setUnitPrice(new BigDecimal(amount));
        line.setAmount(new BigDecimal(amount)); line.setDisplayOrder(order); return line;
    }
}
