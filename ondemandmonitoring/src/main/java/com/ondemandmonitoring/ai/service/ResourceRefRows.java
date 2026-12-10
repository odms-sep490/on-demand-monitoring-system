package com.ondemandmonitoring.ai.service;

import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.ResourceRef;
import java.util.List;

/** Parses {@code id<TAB>name} rows joined by newlines, as produced by the availability queries. */
final class ResourceRefRows {
    private ResourceRefRows() {}

    static List<ResourceRef> parse(String rows) {
        if (rows == null || rows.isBlank()) {
            return List.of();
        }
        return rows.lines()
                .map(line -> line.split("\t", 2))
                .filter(parts -> parts.length == 2 && !parts[0].isBlank())
                .map(parts -> new ResourceRef(parts[0], parts[1]))
                .toList();
    }
}
