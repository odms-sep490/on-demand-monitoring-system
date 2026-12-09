package com.ondemandmonitoring.ai.service;

import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.CombinationSupply;
import com.ondemandmonitoring.ai.dto.AiResourceEstimateResponse.DeviceTypeMatch;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Matches available multi-capability device combinations against required quantities per device type
 * using a two-phase Edmonds-Karp maximum-flow algorithm.
 *
 * <p>Unlike greedy assignment, residual augmenting paths automatically reassign devices across
 * combinations (multi-step swaps) to guarantee the globally maximum number of satisfied slots.
 * Phase 1 prioritizes covering at least one device per required type; Phase 2 fills remaining
 * demand up to the global maximum.
 */
@Component
public class DeviceCombinationMatcher {

    public MatchResult match(Map<String, Integer> demands, List<CombinationSupply> supplies) {
        if (demands == null || demands.isEmpty()) {
            return new MatchResult(0, 0, BigDecimal.ONE.setScale(4, RoundingMode.HALF_UP), true, List.of());
        }

        List<String> demandCodes = new ArrayList<>(demands.keySet());
        int demandCount = demandCodes.size();
        int[] demandQuantities = new int[demandCount];
        Map<String, Integer> codeToDemandIndex = new LinkedHashMap<>();
        int requiredTotal = 0;

        for (int i = 0; i < demandCount; i++) {
            String code = demandCodes.get(i);
            int qty = Math.max(0, demands.getOrDefault(code, 0));
            demandQuantities[i] = qty;
            codeToDemandIndex.put(code, i);
            requiredTotal += qty;
        }

        List<FilteredSupply> filteredSupplies = new ArrayList<>();
        if (supplies != null) {
            for (CombinationSupply supply : supplies) {
                if (supply == null || supply.availableCount() <= 0 || supply.deviceTypeCodes() == null) {
                    continue;
                }
                Set<Integer> matchedDemandIndices = new LinkedHashSet<>();
                for (String code : supply.deviceTypeCodes()) {
                    Integer index = codeToDemandIndex.get(code);
                    if (index != null && demandQuantities[index] > 0) {
                        matchedDemandIndices.add(index);
                    }
                }
                if (!matchedDemandIndices.isEmpty()) {
                    filteredSupplies.add(new FilteredSupply(matchedDemandIndices, supply.availableCount()));
                }
            }
        }

        int supplyCount = filteredSupplies.size();
        int source = 0;
        int supplyOffset = 1;
        int demandOffset = supplyOffset + supplyCount;
        int sink = demandOffset + demandCount;
        int nodeCount = sink + 1;

        @SuppressWarnings("unchecked")
        List<Edge>[] graph = new List[nodeCount];
        for (int i = 0; i < nodeCount; i++) {
            graph[i] = new ArrayList<>();
        }

        for (int i = 0; i < supplyCount; i++) {
            FilteredSupply supply = filteredSupplies.get(i);
            int supplyNode = supplyOffset + i;
            addEdge(graph, source, supplyNode, supply.availableCount());
            for (int demandIndex : supply.demandIndices()) {
                int cap = Math.min(supply.availableCount(), demandQuantities[demandIndex]);
                addEdge(graph, supplyNode, demandOffset + demandIndex, cap);
            }
        }

        // Phase 1: prioritize covering at least 1 device for each required device type.
        Edge[] sinkEdges = new Edge[demandCount];
        for (int j = 0; j < demandCount; j++) {
            int phase1Cap = Math.min(1, demandQuantities[j]);
            sinkEdges[j] = addEdge(graph, demandOffset + j, sink, phase1Cap);
        }
        edmondsKarp(graph, source, sink);

        // Phase 2: expand sink edges to full demand on the same residual graph to reach global max-flow.
        for (int j = 0; j < demandCount; j++) {
            if (demandQuantities[j] > 1) {
                sinkEdges[j].cap += demandQuantities[j] - 1;
            }
        }
        edmondsKarp(graph, source, sink);

        List<DeviceTypeMatch> byType = new ArrayList<>(demandCount);
        int matchedTotal = 0;
        for (int j = 0; j < demandCount; j++) {
            int required = demandQuantities[j];
            int matched = graph[sink].get(sinkEdges[j].rev).cap;
            int shortage = Math.max(0, required - matched);
            matchedTotal += matched;
            byType.add(new DeviceTypeMatch(
                    demandCodes.get(j),
                    required,
                    matched,
                    shortage,
                    ratio(matched, required)));
        }

        return new MatchResult(
                requiredTotal,
                matchedTotal,
                ratio(matchedTotal, requiredTotal),
                matchedTotal == requiredTotal,
                List.copyOf(byType));
    }

    private static Edge addEdge(List<Edge>[] graph, int from, int to, int capacity) {
        Edge forward = new Edge(to, graph[to].size(), capacity);
        Edge backward = new Edge(from, graph[from].size(), 0);
        graph[from].add(forward);
        graph[to].add(backward);
        return forward;
    }

    private static int edmondsKarp(List<Edge>[] graph, int source, int sink) {
        int nodeCount = graph.length;
        int totalPushed = 0;
        int[] parentNode = new int[nodeCount];
        Edge[] parentEdge = new Edge[nodeCount];

        while (true) {
            Arrays.fill(parentNode, -1);
            Arrays.fill(parentEdge, null);
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            parentNode[source] = source;
            queue.add(source);

            while (!queue.isEmpty() && parentNode[sink] == -1) {
                int current = queue.poll();
                for (Edge edge : graph[current]) {
                    if (edge.cap > 0 && parentNode[edge.to] == -1) {
                        parentNode[edge.to] = current;
                        parentEdge[edge.to] = edge;
                        queue.add(edge.to);
                        if (edge.to == sink) {
                            break;
                        }
                    }
                }
            }

            if (parentNode[sink] == -1) {
                break;
            }

            int bottleneck = Integer.MAX_VALUE;
            for (int v = sink; v != source; v = parentNode[v]) {
                bottleneck = Math.min(bottleneck, parentEdge[v].cap);
            }
            for (int v = sink; v != source; v = parentNode[v]) {
                Edge edge = parentEdge[v];
                edge.cap -= bottleneck;
                graph[edge.to].get(edge.rev).cap += bottleneck;
            }
            totalPushed += bottleneck;
        }

        return totalPushed;
    }

    private static BigDecimal ratio(int matched, int required) {
        if (required <= 0) {
            return BigDecimal.ONE.setScale(4, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(matched)
                .divide(BigDecimal.valueOf(required), 4, RoundingMode.HALF_UP);
    }

    private record FilteredSupply(Set<Integer> demandIndices, int availableCount) {}

    private static final class Edge {
        final int to;
        final int rev;
        int cap;

        Edge(int to, int rev, int cap) {
            this.to = to;
            this.rev = rev;
            this.cap = cap;
        }
    }

    public record MatchResult(
            int requiredTotalDevices,
            int matchedTotalDevices,
            BigDecimal fulfillmentRatio,
            boolean fullySatisfied,
            List<DeviceTypeMatch> byDeviceType) {}
}
