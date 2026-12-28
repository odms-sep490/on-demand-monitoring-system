package com.ondemandmonitoring.pricing.service;

import com.ondemandmonitoring.order.objectservice.OrderServiceReader;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.domain.Order;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.*;
import com.ondemandmonitoring.pricing.domain.*;
import com.ondemandmonitoring.pricing.dto.*;
import com.ondemandmonitoring.pricing.enums.*;
import com.ondemandmonitoring.pricing.repository.*;
import java.math.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RuleBasedPricingEngine implements PricingEngine {
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(0);
    private final PricingPolicyRepository policies;
    /** Retained as a constructor dependency for binary/test compatibility; assessments no longer affect pricing. */
    private final CustomWorkAssessmentRepository assessments;
    private final ChecklistPriceCalculator checklistPrices;
    private final OrderLevelPriceCalculator orderLevelPrices;
    private final BaseChecklistPriceCalculator baseChecklistPrices;

    @Autowired
    public RuleBasedPricingEngine(PricingPolicyRepository policies, CustomWorkAssessmentRepository assessments,
            ChecklistPriceCalculator checklistPrices, OrderLevelPriceCalculator orderLevelPrices,
            BaseChecklistPriceCalculator baseChecklistPrices) {
        this.policies = policies;
        this.assessments = assessments;
        this.checklistPrices = checklistPrices;
        this.orderLevelPrices = orderLevelPrices;
        this.baseChecklistPrices = baseChecklistPrices;
    }

    public RuleBasedPricingEngine(PricingPolicyRepository policies, CustomWorkAssessmentRepository assessments,
            ChecklistPriceCalculator checklistPrices, OrderLevelPriceCalculator orderLevelPrices) {
        this(policies, assessments, checklistPrices, orderLevelPrices, new BaseChecklistPriceCalculator());
    }

    /** Test/backward-compatible constructor; production injects the shared order-level calculator above. */
    public RuleBasedPricingEngine(PricingPolicyRepository policies, CustomWorkAssessmentRepository assessments,
            ChecklistPriceCalculator checklistPrices) {
        this(policies, assessments, checklistPrices, new OrderLevelPriceCalculator(), new BaseChecklistPriceCalculator());
    }

    @Override
    @Transactional(readOnly = true)
    public PricingBreakdown calculate(Order order, List<OrderChecklistItem> checklistItems) {
        if (OrderServiceReader.multiple(order)) {
            return calculateObjectOnDemand(order, checklistItems);
        }
        List<PricingBreakdownItem> result = new ArrayList<>();
        // Checklists are the price. Only legacy orders with version-0 checklist snapshots keep a PACKAGE line.
        boolean legacyOrder = order.getService() != null
                && checklistItems.stream().anyMatch(i -> i.getPricingSnapshotVersion() == 0);
        boolean hasAreaPricedChecklist = checklistItems.stream()
                .anyMatch(i -> i.getPricingSnapshotVersion() >= 2 && i.getSourceType() != OrderChecklistSourceType.CUSTOMER_CUSTOM);
        boolean allCatalogItemsAreaPriced = checklistItems.stream()
                .filter(i -> i.getSourceType() != OrderChecklistSourceType.CUSTOMER_CUSTOM)
                .allMatch(i -> i.getPricingSnapshotVersion() >= 2);
        boolean simpleBasePricing = hasAreaPricedChecklist && allCatalogItemsAreaPriced;
        boolean customWork = checklistItems.stream().anyMatch(i -> i.getSourceType() == OrderChecklistSourceType.CUSTOMER_CUSTOM
                && i.getReviewStatus() != ChecklistReviewStatus.REJECTED && i.getReviewStatus() != ChecklistReviewStatus.DUPLICATE);
        // New catalog-only orders have a complete frozen price basis. They do not need an Advanced Pricing Policy.
        PricingPolicy policy = simpleBasePricing && !customWork ? null : resolvePolicy(order);
        BigDecimal base = money(legacyOrder ? order.getService().getBasePrice() : BigDecimal.ZERO);
        if (legacyOrder) add(result, PricingCategory.PACKAGE, order.getService().getName(), BigDecimal.ONE, base, base);

        // Legacy snapshots (version 0) keep the single order-level custom charge; new snapshots price each custom item.
        boolean legacyCustom = checklistItems.stream().anyMatch(i -> i.getSourceType() == OrderChecklistSourceType.CUSTOMER_CUSTOM
                && i.getPricingSnapshotVersion() == 0
                && i.getReviewStatus() != ChecklistReviewStatus.REJECTED && i.getReviewStatus() != ChecklistReviewStatus.DUPLICATE);
        boolean assessmentComplete = true;
        if (legacyCustom) keyed(policy, PricingCategory.RESOURCE, "CUSTOM_BASE").ifPresent(r -> addFixed(result, r, BigDecimal.ONE));

        BigDecimal areaHa = polygonHectares(order);
        BigDecimal altitudeM = decimal(order.getAltitudeM());
        boolean legacyDimensions = order.getService() != null && checklistItems.stream().allMatch(i -> i.getPricingSnapshotVersion() == 0);
        if (legacyDimensions) {
            BigDecimal legacyArea = areaHa;
            ranged(policy, PricingCategory.AREA, legacyArea).ifPresent(rule -> applyRule(result, rule, legacyArea, base));
        }

        List<String> pendingQuotes = new ArrayList<>();
        for (OrderChecklistItem item : checklistItems) {
            if (item.getReviewStatus() == ChecklistReviewStatus.REJECTED || item.getReviewStatus() == ChecklistReviewStatus.DUPLICATE) continue;
            if (item.getPricingSnapshotVersion() == 0) {
                String key = Optional.ofNullable(item.getDifficultySnapshot()).orElse(ChecklistDifficulty.BASIC).name();
                if (item.getScopeRevisionId() != null) {
                    keyed(policy, PricingCategory.CHECKLIST, key).ifPresent(rule -> add(result, rule.getCategory(),
                            shorten(item.getContent()) + " · " + rule.getDescription(),
                            BigDecimal.ONE, money(nz(rule.getFixedAmount())), money(nz(rule.getFixedAmount())),
                            item.getId()));
                } else {
                    keyed(policy, PricingCategory.CHECKLIST, key).ifPresent(rule -> addFixed(result, rule, BigDecimal.ONE));
                }
                continue;
            }
            if (item.getPricingSnapshotVersion() >= 2
                    && item.getSourceType() != OrderChecklistSourceType.CUSTOMER_CUSTOM) {
                var calculation = baseChecklistPrices.calculate(item.getBasePriceSnapshot(),
                        item.getSourceChecklist() == null ? null : item.getSourceChecklist().getStandardAreaM2(),
                        baseChecklistPrices.measureSquareMeters(order.getTargetArea()));
                var priced = baseChecklistPrices.withMediaCharges(
                        baseChecklistPrices.breakdown(item.getSourceChecklist() == null ? null : item.getSourceChecklist().getId(),
                                item.getContent(), calculation),
                        item.getIncludedImageCountSnapshot(), item.getIncludedVideoCountSnapshot(),
                        item.getRequestedImageCount(), item.getRequestedVideoCount(),
                        item.getExtraImageUnitPriceSnapshot(), item.getExtraVideoUnitPriceSnapshot());
                for (ChecklistPriceBreakdown.Line line : priced.lines())
                    add(result, line.category(), shorten(item.getContent()) + " · " + line.description(),
                            line.quantity(), line.unitPrice(), line.amount(), item.getId());
                continue;
            }
            // Priced only from the frozen snapshot plus the policy: later catalog edits cannot change this order.
            boolean customItem = item.getSourceType() == OrderChecklistSourceType.CUSTOMER_CUSTOM;
            String label = shorten(item.getContent());
            ChecklistPriceBreakdown priced;
            {
                ChecklistPriceCalculator.PricingDimensions dimensions = new ChecklistPriceCalculator.PricingDimensions(
                        item.isAreaPricingEnabledSnapshot(), item.isLengthPricingEnabledSnapshot(),
                        item.isAltitudePricingEnabledSnapshot(), item.getIncludedAreaHaSnapshot(),
                        item.getIncludedLengthKmSnapshot(), item.getIncludedAltitudeMSnapshot());
                ChecklistPriceCalculator.RequestContext itemContext = new ChecklistPriceCalculator.RequestContext(
                        areaHa, null, altitudeM);
                priced = checklistPrices.price(policy, new ChecklistPriceCalculator.Input(
                        item.getSourceChecklist() == null ? null : item.getSourceChecklist().getId(), item.getContent(),
                        item.getDifficultySnapshot(), customItem, item.getBasePriceSnapshot(),
                        customItem ? null : item.getIncludedImageCountSnapshot(), customItem ? null : item.getIncludedVideoCountSnapshot(),
                        item.getRequestedImageCount(), item.getRequestedVideoCount(), item.getPricingProfileSnapshot(),
                        item.getStandardVideoDurationSnapshot(), true,
                        dimensions, itemContext));
            }
            for (ChecklistPriceBreakdown.Line line : priced.lines())
                add(result, line.category(), label + " · " + line.description(), line.quantity(), line.unitPrice(), line.amount(),
                        item.getId());
        }
        // OUTPUT, permit and other order-level charges are calculated once per order, never once per checklist/visit.
        if (!simpleBasePricing) {
            orderLevelPrices.calculate(policy, OrderLevelPriceCalculator.Context.order(order, checklistItems), subtotal(result), base).stream()
                    .map(OrderLevelPriceCalculator.Charge::line)
                    .filter(line -> line.amount().signum() != 0)
                    .forEach(result::add);
        }

        BigDecimal total = subtotal(result);
        if (total.signum() < 0) throw new ApiException(ErrorCode.PRICING_CALCULATION_FAILED);
        // Work assessment is only forced for legacy custom items; v1 custom items are priced by the policy or quoted per item.
        return new PricingBreakdown(policy == null ? null : policy.getId(), policy == null ? 0 : policy.getPolicyVersion(),
                policy == null ? "VND" : policy.getCurrency(), total,
                customWork, assessmentComplete,
                List.copyOf(result), List.copyOf(pendingQuotes));
    }

    private PricingBreakdown calculateObjectOnDemand(Order order, List<OrderChecklistItem> checklistItems) {
        PricingPolicy policy = resolvePolicy(order);
        List<OrderChecklistItem> billable = checklistItems.stream()
                .filter(item -> item.getReviewStatus() != ChecklistReviewStatus.REJECTED
                        && item.getReviewStatus() != ChecklistReviewStatus.DUPLICATE)
                .toList();
        boolean customWork = billable.stream()
                .anyMatch(item -> item.getSourceType() == OrderChecklistSourceType.CUSTOMER_CUSTOM
                        || item.isManagerQuoteRequired());
        if (billable.isEmpty()) {
            return new PricingBreakdown(policy.getId(), policy.getPolicyVersion(), policy.getCurrency(),
                    ZERO, customWork, true, List.of(), List.of());
        }

        List<PricingBreakdownItem> result = new ArrayList<>();
        Map<String, List<OrderChecklistItem>> itemsByObject = new LinkedHashMap<>();
        for (OrderChecklistItem item : billable) {
            String key = item.getObjectId() != null ? item.getObjectId().toString() : "__order__";
            itemsByObject.computeIfAbsent(key, ignored -> new ArrayList<>()).add(item);
        }

        BigDecimal fallbackOrderAreaHa = polygonHectares(order);
        BigDecimal altitudeM = decimal(order.getAltitudeM());

        // Tier 2 & Tier 3: per monitoring object and per checklist item
        for (var group : itemsByObject.values()) {
            BigDecimal objectItemsSubtotal = ZERO;
            OrderChecklistItem representative = group.getFirst();
            BigDecimal objectAreaHa = resolveObjectAreaHa(representative, fallbackOrderAreaHa);
            TerrainType terrain = resolveObjectTerrain(representative);

            for (OrderChecklistItem item : group) {
                String label = shorten(item.getContent());
                BigDecimal itemSubtotal = ZERO;
                if (item.getPricingSnapshotVersion() >= 2 && item.getSourceChecklist() != null) {
                    var calculation = baseChecklistPrices.calculate(item.getBasePriceSnapshot(),
                            item.getSourceChecklist().getStandardAreaM2(),
                            item.getObjectAreaM2Snapshot() != null && item.getObjectAreaM2Snapshot().signum() > 0
                                    ? item.getObjectAreaM2Snapshot()
                                    : baseChecklistPrices.measureSquareMeters(order.getTargetArea()));
                    var priced = baseChecklistPrices.withMediaCharges(
                            baseChecklistPrices.breakdown(item.getSourceChecklist().getId(), item.getContent(), calculation),
                            item.getIncludedImageCountSnapshot(), item.getIncludedVideoCountSnapshot(),
                            item.getRequestedImageCount(), item.getRequestedVideoCount(),
                            item.getExtraImageUnitPriceSnapshot(), item.getExtraVideoUnitPriceSnapshot());
                    for (ChecklistPriceBreakdown.Line line : priced.lines()) {
                        add(result, line.category(), label + " · " + line.description(),
                                line.quantity(), line.unitPrice(), line.amount(), item.getId());
                        itemSubtotal = itemSubtotal.add(line.amount());
                    }
                } else {
                    String profile = item.getPricingProfileSnapshot();
                    if (profile == null || profile.isBlank()) {
                        profile = ChecklistPriceCalculator.GENERIC_CUSTOMER_ADDED_PROFILE;
                    }
                    BigDecimal explicitBase = nz(item.getBasePriceSnapshot());
                    boolean usePolicyBase = explicitBase.signum() <= 0;
                    ChecklistPriceBreakdown priced = checklistPrices.price(policy, new ChecklistPriceCalculator.Input(
                            item.getSourceChecklist() == null ? null : item.getSourceChecklist().getId(),
                            item.getContent(),
                            item.getDifficultySnapshot(),
                            usePolicyBase,
                            usePolicyBase ? null : explicitBase,
                            usePolicyBase ? null : item.getIncludedImageCountSnapshot(),
                            usePolicyBase ? null : item.getIncludedVideoCountSnapshot(),
                            item.getRequestedImageCount(),
                            item.getRequestedVideoCount(),
                            profile,
                            item.getStandardVideoDurationSnapshot(),
                            false,
                            ChecklistPriceCalculator.PricingDimensions.disabled(),
                            new ChecklistPriceCalculator.RequestContext(BigDecimal.ZERO, BigDecimal.ZERO, altitudeM)));
                    for (ChecklistPriceBreakdown.Line line : priced.lines()) {
                        add(result, line.category(), label + " · " + line.description(),
                                line.quantity(), line.unitPrice(), line.amount(), item.getId());
                        itemSubtotal = itemSubtotal.add(line.amount());
                    }
                }

                // Tier 3 Payload / Sensor multiplier on item work subtotal
                String sensorKey = resolveSensorRuleKey(item, order);
                PricingRule sensorRule = keyed(policy, PricingCategory.RESOURCE, sensorKey).orElse(null);
                if (sensorRule != null && sensorRule.getCalculationType() == PricingCalculationType.MULTIPLIER
                        && itemSubtotal.signum() > 0) {
                    BigDecimal sensorDelta = itemSubtotal.multiply(nz(sensorRule.getMultiplier()).subtract(BigDecimal.ONE))
                            .setScale(0, RoundingMode.HALF_UP);
                    sensorDelta = roundThousand(sensorDelta);
                    if (sensorDelta.signum() > 0) {
                        add(result, PricingCategory.RESOURCE,
                                label + " · " + sensorRule.getDescription(),
                                BigDecimal.ONE, sensorDelta, sensorDelta, item.getId());
                        itemSubtotal = itemSubtotal.add(sensorDelta);
                    }
                }
                objectItemsSubtotal = objectItemsSubtotal.add(itemSubtotal);
            }

            // Tier 2 Object Area excess (once per object, attached to its representative item for Milestone distribution)
            if (objectAreaHa.signum() > 0) {
                BigDecimal includedAreaHa = BigDecimal.valueOf(checklistPrices.customIncludedAreaHa(policy));
                BigDecimal excessHa = objectAreaHa.subtract(includedAreaHa).max(BigDecimal.ZERO);
                if (excessHa.signum() > 0) {
                    BigDecimal rate = policy.getRules().stream()
                            .filter(PricingRule::isEnabled)
                            .filter(r -> r.getCategory() == PricingCategory.MEDIA
                                    && r.getMediaComponent() == MediaPricingComponent.EXTRA_AREA)
                            .findFirst()
                            .map(r -> money(r.getFixedAmount()))
                            .orElse(ZERO);
                    BigDecimal areaCharge = roundThousand(money(rate.multiply(excessHa)));
                    if (areaCharge.signum() > 0) {
                        add(result, PricingCategory.AREA,
                                shorten(representative.getContent()) + " · Phụ phí diện tích đối tượng vượt "
                                        + includedAreaHa.stripTrailingZeros().toPlainString() + " ha ("
                                        + excessHa.stripTrailingZeros().toPlainString() + " ha)",
                                excessHa, rate, areaCharge, representative.getId());
                        objectItemsSubtotal = objectItemsSubtotal.add(areaCharge);
                    }
                }
            }

            // Tier 2 Terrain / Risk multiplier per object
            PricingRule terrainRule = keyed(policy, PricingCategory.TERRAIN, terrain.name()).orElse(null);
            if (terrainRule != null && terrainRule.getCalculationType() == PricingCalculationType.MULTIPLIER
                    && objectItemsSubtotal.signum() > 0) {
                BigDecimal terrainDelta = roundThousand(objectItemsSubtotal
                        .multiply(nz(terrainRule.getMultiplier()).subtract(BigDecimal.ONE))
                        .setScale(0, RoundingMode.HALF_UP));
                if (terrainDelta.signum() > 0) {
                    add(result, PricingCategory.TERRAIN,
                            shorten(representative.getContent()) + " · " + terrainRule.getDescription(),
                            BigDecimal.ONE, terrainDelta, terrainDelta, representative.getId());
                }
            }
        }

        // Tier 1 Order-level fixed mobilization, permit, urgent SLA, multi-object discount, and floor
        BigDecimal dispatchAmount = ZERO;
        PricingRule dispatchRule = keyed(policy, PricingCategory.RESOURCE, "DISPATCH_BASE").orElse(null);
        if (dispatchRule != null) {
            dispatchAmount = money(dispatchRule.getFixedAmount());
            add(result, PricingCategory.RESOURCE, dispatchRule.getDescription(),
                    BigDecimal.ONE, dispatchAmount, dispatchAmount);
        }

        var compliance = order.getFlightCompliance();
        boolean permitRequired = compliance != null && (Boolean.TRUE.equals(compliance.getPermitRequired())
                || compliance.getPermitStatus() == OrderPermitStatus.NEED_SUPPORT);
        if (permitRequired) {
            keyed(policy, PricingCategory.PERMIT, "REQUIRED")
                    .ifPresent(rule -> addFixed(result, rule, BigDecimal.ONE));
        }

        if (isUrgentDispatch(order)) {
            PricingRule urgentRule = keyed(policy, PricingCategory.CONDITION, "URGENT_SLA").orElse(null);
            if (urgentRule != null && dispatchAmount.signum() > 0) {
                BigDecimal urgentFee = roundThousand(subtotal(result).multiply(nz(urgentRule.getPercentage()))
                        .divide(new BigDecimal("100"), 0, RoundingMode.HALF_UP));
                if (urgentFee.signum() > 0) {
                    add(result, PricingCategory.CONDITION, urgentRule.getDescription(),
                            BigDecimal.ONE, urgentFee, urgentFee);
                }
            }
        }

        long distinctRealObjects = itemsByObject.keySet().stream().filter(k -> !"__order__".equals(k)).count();
        if (distinctRealObjects > 1) {
            PricingRule multiObjectDiscount = keyed(policy, PricingCategory.DISCOUNT, "MULTI_OBJECT_CONSOLIDATION")
                    .orElse(null);
            if (multiObjectDiscount != null) {
                BigDecimal perExtraObject = money(multiObjectDiscount.getFixedAmount()).abs();
                BigDecimal discountCount = BigDecimal.valueOf(distinctRealObjects - 1);
                BigDecimal rawDiscount = perExtraObject.multiply(discountCount);
                BigDecimal maxAllowedDiscount = subtotal(result).subtract(nz(policy.getMinimumPrice())).max(ZERO);
                BigDecimal effectiveDiscount = rawDiscount.min(maxAllowedDiscount);
                if (effectiveDiscount.signum() > 0) {
                    add(result, PricingCategory.DISCOUNT,
                            multiObjectDiscount.getDescription() + " (" + discountCount.toPlainString() + " đối tượng thêm)",
                            discountCount, perExtraObject.negate(), effectiveDiscount.negate());
                }
            }
        }

        BigDecimal floor = money(policy.getMinimumPrice());
        BigDecimal currentTotal = subtotal(result);
        if (floor.signum() > 0 && currentTotal.compareTo(floor) < 0) {
            BigDecimal topUp = floor.subtract(currentTotal);
            add(result, PricingCategory.RESOURCE,
                    "Bù giá sàn tối thiểu ca bay On-Demand",
                    BigDecimal.ONE, topUp, topUp);
            currentTotal = subtotal(result);
        }

        if (currentTotal.signum() < 0) {
            throw new ApiException(ErrorCode.PRICING_CALCULATION_FAILED);
        }
        return new PricingBreakdown(policy.getId(), policy.getPolicyVersion(), policy.getCurrency(),
                currentTotal, customWork, true, List.copyOf(result), List.of());
    }

    private BigDecimal resolveObjectAreaHa(OrderChecklistItem item, BigDecimal fallbackHa) {
        if (item != null && item.getObjectAreaM2Snapshot() != null && item.getObjectAreaM2Snapshot().signum() > 0) {
            return item.getObjectAreaM2Snapshot().divide(BigDecimal.valueOf(10_000), 3, RoundingMode.HALF_UP);
        }
        return fallbackHa;
    }

    private TerrainType resolveObjectTerrain(OrderChecklistItem item) {
        return item != null && item.getTerrainTypeSnapshot() != null
                ? item.getTerrainTypeSnapshot()
                : TerrainType.FLAT;
    }

    private String resolveSensorRuleKey(OrderChecklistItem item, Order order) {
        String combined = (Optional.ofNullable(item.getServiceCodeSnapshot()).orElse("")
                + " " + Optional.ofNullable(item.getContent()).orElse("")
                + " " + Optional.ofNullable(order.getFlightPurpose()).orElse("")).toUpperCase(Locale.ROOT);
        if (combined.contains("LIDAR") || combined.contains("MULTISPECTRAL") || combined.contains("NDVI")
                || combined.contains("ĐA PHỔ")) {
            return "SENSOR_LIDAR_MULTI";
        }
        if (combined.contains("THERMAL") || combined.contains("NHIỆT") || combined.contains("SOLAR")
                || combined.contains("IR_SCAN")) {
            return "SENSOR_THERMAL";
        }
        if (combined.contains("RTK") || combined.contains("ZOOM") || combined.contains("3D")
                || combined.contains("ORTHO") || combined.contains("BIM") || combined.contains("TOPO")) {
            return "SENSOR_ZOOM_RTK";
        }
        return "SENSOR_RGB";
    }

    private boolean isUrgentDispatch(Order order) {
        if (order.getPreferredDateFrom() == null) {
            return false;
        }
        java.time.ZoneId zone = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
        java.time.LocalDate createdDate = (order.getCreatedAt() != null ? order.getCreatedAt() : Instant.now())
                .atZone(zone).toLocalDate();
        long daysBetween = java.time.temporal.ChronoUnit.DAYS.between(createdDate, order.getPreferredDateFrom());
        return daysBetween >= 0 && daysBetween < 3;
    }

    private static BigDecimal roundThousand(BigDecimal value) {
        if (value == null || value.signum() == 0) {
            return ZERO;
        }
        return value.divide(BigDecimal.valueOf(1_000), 0, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(1_000));
    }

    private PricingPolicy resolvePolicy(Order order) {
        if (order.getPricingPolicyId() != null && !order.getPricingPolicyId().isBlank()) {
            PricingPolicy policy = policies.findWithRulesById(order.getPricingPolicyId())
                    .orElseThrow(() -> new ApiException(ErrorCode.PRICING_POLICY_NOT_FOUND));
            if (order.getPricingPolicyVersion() != null
                    && policy.getPolicyVersion() != order.getPricingPolicyVersion())
                throw new ApiException(ErrorCode.PRICING_CALCULATION_FAILED, "Order pricing policy version mismatch");
            return policy;
        }
        return policies.findEffectiveActive(Instant.now()).stream().findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.PRICING_POLICY_NOT_FOUND));
    }

    private void applyRule(List<PricingBreakdownItem> out, PricingRule rule, BigDecimal value, BigDecimal base) {
        if (rule.getCalculationType() == PricingCalculationType.MANUAL_QUOTE)
            throw new ApiException(ErrorCode.CUSTOM_WORK_PRICING_INCOMPLETE, rule.getDescription());
        BigDecimal quantity = BigDecimal.ONE;
        BigDecimal amount;
        switch (rule.getCalculationType()) {
            case FIXED, ACTUAL_COST, RESOURCE_BASED -> amount = nz(rule.getFixedAmount());
            case PERCENT_OF_BASE -> amount = base.multiply(nz(rule.getPercentage())).divide(new BigDecimal("100"), 0, RoundingMode.HALF_UP);
            case PER_UNIT -> { quantity = value; amount = nz(rule.getFixedAmount()).multiply(value); }
            case PER_BLOCK, TIERED_BLOCK -> {
                BigDecimal chargeable = value.subtract(nz(rule.getMinValue())).max(BigDecimal.ZERO);
                quantity = chargeable.divide(positive(rule.getUnitSize()), 0, RoundingMode.CEILING);
                amount = nz(rule.getFixedAmount()).multiply(quantity);
                if (rule.getCalculationType() == PricingCalculationType.TIERED_BLOCK)
                    amount = amount.add(nz(rule.getBaseAmount()));
            }
            case MULTIPLIER -> amount = base.multiply(nz(rule.getMultiplier()).subtract(BigDecimal.ONE)).setScale(0, RoundingMode.HALF_UP);
            default -> throw new ApiException(ErrorCode.PRICING_CALCULATION_FAILED);
        }
        if (rule.getCategory() == PricingCategory.DISCOUNT && amount.signum() > 0) amount = amount.negate();
        BigDecimal unit = quantity.signum() == 0 ? ZERO : amount.divide(quantity, 0, RoundingMode.HALF_UP);
        add(out, rule.getCategory(), rule.getDescription(), quantity, unit, money(amount));
    }
    private void addFixed(List<PricingBreakdownItem> out, PricingRule rule, BigDecimal quantity) {
        BigDecimal unit = nz(rule.getFixedAmount());
        add(out, rule.getCategory(), rule.getDescription(), quantity, unit, money(unit.multiply(quantity)));
    }
    private Optional<PricingRule> ranged(PricingPolicy policy, PricingCategory category, BigDecimal value) {
        return enabled(policy, category).stream().filter(r -> (r.getMinValue() == null || value.compareTo(r.getMinValue()) > 0)
                && (r.getMaxValue() == null || value.compareTo(r.getMaxValue()) <= 0)).findFirst();
    }
    private Optional<PricingRule> keyed(PricingPolicy policy, PricingCategory category, String key) {
        return enabled(policy, category).stream().filter(r -> r.getRuleKey().equalsIgnoreCase(key)).findFirst();
    }
    private List<PricingRule> enabled(PricingPolicy policy, PricingCategory category) {
        return policy.getRules().stream().filter(PricingRule::isEnabled).filter(r -> r.getCategory() == category).toList();
    }
    private BigDecimal polygonHectares(Order order) {
        if (order.getTargetArea() == null) return BigDecimal.ZERO;
        return baseChecklistPrices.measureSquareMeters(order.getTargetArea())
                .divide(BigDecimal.valueOf(10_000), 3, RoundingMode.HALF_UP);
    }
    private String shorten(String text) {
        if (text == null) return "";
        return text.length() <= 80 ? text : text.substring(0, 77) + "...";
    }
    private BigDecimal subtotal(List<PricingBreakdownItem> items) { return items.stream().map(PricingBreakdownItem::amount).reduce(ZERO, BigDecimal::add); }
    private void add(List<PricingBreakdownItem> out, PricingCategory c, String d, BigDecimal q, BigDecimal u, BigDecimal a) { if (a.signum() != 0 || c == PricingCategory.PACKAGE) out.add(new PricingBreakdownItem(c, d, q, u, a)); }
    private void add(List<PricingBreakdownItem> out, PricingCategory c, String d, BigDecimal q, BigDecimal u, BigDecimal a,
            String checklistItemId) {
        if (a.signum() != 0) out.add(new PricingBreakdownItem(c, d, q, u, a, checklistItemId));
    }
    private BigDecimal decimal(Double value) { return value == null ? BigDecimal.ZERO : BigDecimal.valueOf(value); }
    private BigDecimal nz(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }
    private BigDecimal positive(BigDecimal value) { return value == null || value.signum() <= 0 ? BigDecimal.ONE : value; }
    private BigDecimal money(BigDecimal value) { return nz(value).setScale(0, RoundingMode.HALF_UP); }
}
