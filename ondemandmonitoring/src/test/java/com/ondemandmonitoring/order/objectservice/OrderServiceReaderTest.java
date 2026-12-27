package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.mapper.OrderMapper;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Model;
import com.ondemandmonitoring.order.repository.OrderRepository;
import com.ondemandmonitoring.service.domain.Service;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

class OrderServiceReaderTest {
    private final OrderMapper mapper = Mappers.getMapper(OrderMapper.class);

    @Test
    void legacyOrderKeepsItsCatalogService() {
        var service = new Service();
        service.setId("catalog");
        service.setName("Inspection");
        var order = Order.builder().service(service).build();
        var dto = mapper.toResponse(order);
        OrderServiceReader.single(dto);
        assertEquals(Model.SINGLE_SERVICE, order.getServiceModel());
        assertEquals("catalog", dto.getServiceId());
        assertEquals(List.of("Inspection"), dto.getServiceSummary().serviceNames());
        assertEquals(0, dto.getServiceSummary().objectCount());
    }

    @Test
    void readsAndLocksWithoutLegacyServiceWhileLegacyLabelRemainsSingleOnly() {
        var order = Order.builder().serviceModel(Model.OBJECT_SERVICES).build();
        var dto = mapper.toResponse(order);
        assertEquals(Model.OBJECT_SERVICES, dto.getServiceModel());
        assertNull(dto.getServiceId());
        var repository = mock(OrderRepository.class);
        when(repository.lockOrderRow("order")).thenReturn(Optional.of(order));
        when(repository.findByIdForUpdate("order")).thenCallRealMethod();
        assertEquals(Optional.of(order), repository.findByIdForUpdate("order"));
        assertThrows(ApiException.class, () -> OrderServiceReader.legacyLabel(order));
        assertEquals("Dịch vụ theo đối tượng", OrderServiceReader.serviceLabel(order, null));
    }
}
