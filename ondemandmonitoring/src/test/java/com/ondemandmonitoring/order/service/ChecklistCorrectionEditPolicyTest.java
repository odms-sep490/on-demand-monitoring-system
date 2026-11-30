package com.ondemandmonitoring.order.service;

import com.ondemandmonitoring.finance.domain.Quote;
import com.ondemandmonitoring.finance.enums.QuoteStatus;
import com.ondemandmonitoring.finance.repository.*;
import com.ondemandmonitoring.mission.repository.*;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.order.service.impl.OrderChecklistEditPolicy;
import com.ondemandmonitoring.user.domain.User;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChecklistCorrectionEditPolicyTest {
    @Test void onlyChecklistCorrectionAllowsChecklistEditingAndCommercialLocksStillApply() {
        var quotes = mock(QuoteRepository.class);
        var policy = new OrderChecklistEditPolicy(quotes, mock(InvoiceRepository.class), mock(MissionRepository.class),
                mock(MissionChecklistAssignmentRepository.class), mock(MissionChecklistExecutionRepository.class));
        var customer = new User(); customer.setId("customer");
        var order = new Order(); order.setId("order"); order.setCustomer(customer);
        order.setOrderStatus(OrderStatus.NEEDS_INFO); order.setRequestedUpdateScope("CHECKLIST");
        assertThat(policy.evaluate(order, "customer").canEdit()).isTrue();
        assertThat(policy.evaluate(order, "other").canEdit()).isFalse();
        order.setRequestedUpdateScope("LOCATION");
        assertThat(policy.evaluate(order, "customer").canEdit()).isFalse();
        order.setRequestedUpdateScope("CHECKLIST");
        var quote = new Quote(); quote.setStatus(QuoteStatus.ACCEPTED_BY_CUSTOMER);
        when(quotes.findHistory("order")).thenReturn(List.of(quote));
        assertThat(policy.evaluate(order, "customer").canEdit()).isFalse();
    }
}
