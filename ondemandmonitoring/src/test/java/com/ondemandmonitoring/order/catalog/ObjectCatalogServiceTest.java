package com.ondemandmonitoring.order.catalog;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObjectCatalogServiceTest {

  private static Limits limits(int objectLimit, int warnAt) {
    return new Limits(
        true, 50, 90, 80, 10, 50, 90, objectLimit, warnAt, 1, 5, 30, 10, 100, 20);
  }

  @Test
  void autoWarnAtFollowsEightyPercentOfObjectLimit() {
    assertEquals(8, Limits.autoWarnAt(10));
    assertEquals(12, Limits.autoWarnAt(15));
    assertEquals(16, Limits.autoWarnAt(20));
    assertEquals(40, Limits.autoWarnAt(50));
    assertEquals(1, Limits.autoWarnAt(1));
  }

  @Test
  void saveLimitsAutoCalculatesWarnAtAndRejectsExceedingServicePerOrder() {
    var repo = mock(ObjectCatalogRepository.class);
    var actor = mock(AuthenticatedUserResolver.class);
    when(actor.getCurrentUserId()).thenReturn("admin-1");
    var initial =
        new ObjectCatalog(1L, List.of(), List.of(), List.of(), List.of(), limits(10, 8));
    var updated =
        new ObjectCatalog(2L, List.of(), List.of(), List.of(), List.of(), limits(15, 12));
    when(repo.advance(1L)).thenReturn(true);
    when(repo.load()).thenReturn(initial, updated);
    when(repo.servicePerOrderLimit()).thenReturn(20);

    var service = new ObjectCatalogService(repo, actor);
    service.saveLimits(1L, limits(15, 1));

    verify(repo).saveLimits(limits(15, 12));
    verify(repo).log(updated, "admin-1", "SETTINGS");

    when(repo.advance(2L)).thenReturn(true);
    when(repo.load()).thenReturn(updated);
    assertThrows(ApiException.class, () -> service.saveLimits(2L, limits(25, 20)));
    verify(repo, never()).saveLimits(limits(25, 20));
  }
}
