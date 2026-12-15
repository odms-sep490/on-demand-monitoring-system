package com.ondemandmonitoring.service.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** The shared catalog feeds every order, so customers and staff must never be able to change it. */
class CatalogWriteAuthorizationTest {

    @Test
    void everyCatalogWriteEndpointIsLimitedToAdminAndManager() {
        for (Class<?> controller : new Class<?>[] {DeliverableTypeController.class, ServiceDeliverableController.class}) {
            Arrays.stream(controller.getDeclaredMethods())
                    .filter(method -> method.isAnnotationPresent(PostMapping.class)
                            || method.isAnnotationPresent(PutMapping.class)
                            || method.isAnnotationPresent(DeleteMapping.class))
                    .forEach(method -> {
                        PreAuthorize rule = method.getAnnotation(PreAuthorize.class);
                        assertEquals("hasAnyRole('ADMIN', 'MANAGER')", rule == null ? null : rule.value(),
                                controller.getSimpleName() + "." + method.getName());
                    });
        }
    }
}
