package com.ondemandmonitoring.order.service;

import com.ondemandmonitoring.order.domain.Order;
import java.util.Optional;

@FunctionalInterface
public interface OrderLock {
    Optional<Order> findByIdForUpdate(String id);
}
