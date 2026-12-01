package com.ondemandmonitoring.finance.dto;

import java.util.List;

/** Immutable scope shown to the customer for this particular quote version. */
public record ChecklistGuidanceSnapshot(int schemaVersion, List<Item> items, List<Review> reviews) {
    public ChecklistGuidanceSnapshot(int schemaVersion, List<Item> items) {
        this(schemaVersion, items, List.of());
    }
    public record Review(String itemId, String content,
            com.ondemandmonitoring.order.enums.ChecklistReviewStatus status,
            String managerNote, String duplicateOfItemId, String duplicateOfItemContent) {}
    public ChecklistGuidanceSnapshot {
        items = List.copyOf(items);
        reviews = reviews == null ? List.of() : List.copyOf(reviews);
    }

    public record Item(String itemId, long checklistRevision, long guidanceVersion,
            String description, List<String> executionSteps, List<String> inputRequirements,
            List<String> expectedOutputs) {
        public Item {
            executionSteps = List.copyOf(executionSteps);
            inputRequirements = List.copyOf(inputRequirements);
            expectedOutputs = List.copyOf(expectedOutputs);
        }
    }
}
