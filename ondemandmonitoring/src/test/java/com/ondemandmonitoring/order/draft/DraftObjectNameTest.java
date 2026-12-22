package com.ondemandmonitoring.order.draft;

import static com.ondemandmonitoring.order.draft.OrderDraftService.suggestedName;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class DraftObjectNameTest {
  @Test
  void usesMapLabelAndDoesNotCountOtherObjects() {
    var names = List.of("Sân thể thao", "Nhà A");
    assertEquals("Nhà B", suggestedName(" Nhà B ", "Nhà và công trình", names));
    assertEquals("Nhà và công trình", suggestedName(" ", "Nhà và công trình", names));
    assertEquals("Sân thể thao 2", suggestedName("", "Sân thể thao", names));
  }

  @Test
  void skipsOccupiedNamesAndRespectsTheFieldLimit() {
    assertEquals("A 3", suggestedName("A", "Building", List.of("a", " A 2 ")));
    String longName = "x".repeat(150);
    assertEquals("x".repeat(148) + " 2", suggestedName(longName, "Building", List.of(longName)));
  }
}
