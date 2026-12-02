package com.ondemandmonitoring.pricing.service;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.pricing.domain.PricingPolicy;
import com.ondemandmonitoring.pricing.domain.PricingRule;
import com.ondemandmonitoring.pricing.dto.CustomerAddedChecklistPricingConfig;
import com.ondemandmonitoring.pricing.enums.MediaPricingComponent;
import com.ondemandmonitoring.pricing.enums.PricingCalculationType;
import com.ondemandmonitoring.pricing.enums.PricingCategory;
import com.ondemandmonitoring.pricing.enums.PricingPolicyStatus;
import com.ondemandmonitoring.pricing.enums.PricingRounding;
import com.ondemandmonitoring.pricing.repository.PricingPolicyRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerAddedChecklistPricingService {
    private static final String PROFILE = ChecklistPriceCalculator.GENERIC_CUSTOMER_ADDED_PROFILE;
    private static final String LEGACY_PROFILE = ChecklistPriceCalculator.LEGACY_CUSTOM_PROFILE;
    private static final String DEFAULT_PROFILE = ChecklistPriceCalculator.DEFAULT_PROFILE;
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private static final List<MediaPricingComponent> CONFIGURED_COMPONENTS = List.of(
            MediaPricingComponent.CHECKLIST_BASE,
            MediaPricingComponent.INCLUDED_IMAGE,
            MediaPricingComponent.INCLUDED_VIDEO,
            MediaPricingComponent.INCLUDED_AREA,
            MediaPricingComponent.EXTRA_AREA,
            MediaPricingComponent.EXTRA_IMAGE,
            MediaPricingComponent.EXTRA_VIDEO);

    private final PricingPolicyRepository policies;
    private final Clock clock;

    public CustomerAddedChecklistPricingService(PricingPolicyRepository policies, Clock clock) {
        this.policies = policies;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CustomerAddedChecklistPricingConfig.Settings get() {
        PricingPolicy policy = activePolicy();
        return settings(policy);
    }

    @Transactional
    public CustomerAddedChecklistPricingConfig.Settings update(CustomerAddedChecklistPricingConfig.Update request) {
        PricingPolicy current = policies.findEffectiveActiveForUpdate(clock.instant()).stream().findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.PRICING_POLICY_NOT_FOUND));
        if (current.getPolicyVersion() != request.expectedPolicyVersion())
            throw new ApiException(ErrorCode.STALE_PRICING_POLICY,
                    "The active pricing policy changed. Reload the settings before saving.");

        validateTiers(request.extraImageTiers(), "extra image");
        validateTiers(request.extraVideoTiers(), "extra video");

        Instant now = clock.instant();
        PricingPolicy replacement = copyPolicy(current);
        replacement.setPolicyVersion(policies.findMaxPolicyVersion() + 1);
        replacement.setStatus(PricingPolicyStatus.ACTIVE);
        replacement.setEffectiveFrom(now);
        replacement.setEffectiveTo(null);

        List<PricingRule> rules = current.getRules().stream()
                .map(this::copyRule)
                .filter(rule -> !isConfiguredCustomRule(rule))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        int priority = rules.stream().mapToInt(PricingRule::getPriority).max().orElse(-1) + 1;
        rules.add(includedRule(MediaPricingComponent.CHECKLIST_BASE, request.basePrice(), null, priority++));
        rules.add(includedRule(MediaPricingComponent.INCLUDED_IMAGE, ZERO, request.includedImages(), priority++));
        rules.add(includedRule(MediaPricingComponent.INCLUDED_VIDEO, ZERO, request.includedVideos(), priority++));
        rules.add(includedRule(MediaPricingComponent.INCLUDED_AREA, ZERO, request.includedAreaHa(), priority++));
        rules.add(includedRule(MediaPricingComponent.EXTRA_AREA, request.extraAreaPricePerHa(), null, priority++));
        rules.addAll(tierRules(MediaPricingComponent.EXTRA_IMAGE, request.extraImageTiers(), priority));
        priority += request.extraImageTiers().size();
        rules.addAll(tierRules(MediaPricingComponent.EXTRA_VIDEO, request.extraVideoTiers(), priority));

        current.setStatus(PricingPolicyStatus.SUPERSEDED);
        current.setEffectiveTo(now);
        policies.saveAndFlush(current);

        replacement.replaceRules(rules);
        PricingPolicy saved = policies.saveAndFlush(replacement);
        return settings(saved);
    }

    private PricingPolicy activePolicy() {
        return policies.findEffectiveActive(clock.instant()).stream().findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.PRICING_POLICY_NOT_FOUND));
    }

    private CustomerAddedChecklistPricingConfig.Settings settings(PricingPolicy policy) {
        return new CustomerAddedChecklistPricingConfig.Settings(
                policy.getPolicyVersion(), policy.getEffectiveFrom(),
                amount(policy, MediaPricingComponent.CHECKLIST_BASE, ZERO),
                includedQuantity(policy, MediaPricingComponent.INCLUDED_AREA),
                amount(policy, MediaPricingComponent.EXTRA_AREA, ZERO),
                includedQuantity(policy, MediaPricingComponent.INCLUDED_IMAGE),
                includedQuantity(policy, MediaPricingComponent.INCLUDED_VIDEO),
                configuredTiers(policy, MediaPricingComponent.EXTRA_IMAGE),
                configuredTiers(policy, MediaPricingComponent.EXTRA_VIDEO));
    }

    private BigDecimal amount(PricingPolicy policy, MediaPricingComponent component, BigDecimal fallback) {
        return profileRules(policy, component).stream().findFirst()
                .map(rule -> rule.getFixedAmount() == null ? fallback : rule.getFixedAmount())
                .orElse(fallback);
    }

    private int includedQuantity(PricingPolicy policy, MediaPricingComponent component) {
        return profileRules(policy, component).stream().findFirst()
                .map(PricingRule::getIncludedQuantity)
                .filter(Objects::nonNull)
                .orElse(0);
    }

    private List<PricingRule> profileRules(PricingPolicy policy, MediaPricingComponent component) {
        List<PricingRule> rules = policy.getRules().stream()
                .filter(PricingRule::isEnabled)
                .filter(rule -> rule.getCategory() == PricingCategory.MEDIA)
                .filter(rule -> rule.getMediaComponent() == component)
                .filter(rule -> rule.getChecklistDefinitionId() == null)
                .toList();
        List<PricingRule> custom = rules.stream()
                .filter(rule -> PROFILE.equalsIgnoreCase(rule.getPricingProfile())).toList();
        if (!custom.isEmpty()) return custom;
        return rules.stream().filter(rule -> LEGACY_PROFILE.equalsIgnoreCase(rule.getPricingProfile())).toList();
    }

    private List<CustomerAddedChecklistPricingConfig.MediaTier> configuredTiers(
            PricingPolicy policy, MediaPricingComponent component) {
        List<PricingRule> custom = profileRules(policy, component);
        if (custom.isEmpty()) {
            custom = policy.getRules().stream()
                    .filter(PricingRule::isEnabled)
                    .filter(rule -> rule.getCategory() == PricingCategory.MEDIA)
                    .filter(rule -> rule.getMediaComponent() == component)
                    .filter(rule -> rule.getChecklistDefinitionId() == null)
                    .filter(rule -> DEFAULT_PROFILE.equalsIgnoreCase(rule.getPricingProfile()))
                    .toList();
        }
        return custom.stream()
                .sorted(Comparator.comparing(rule -> rule.getMinValue() == null ? ZERO : rule.getMinValue()))
                .map(rule -> new CustomerAddedChecklistPricingConfig.MediaTier(
                        (rule.getMinValue() == null ? ZERO : rule.getMinValue()).intValue() + 1,
                        rule.getMaxValue() == null ? null : rule.getMaxValue().intValue(),
                        rule.getUnitSize() == null ? 1 : rule.getUnitSize().intValue(),
                        rule.getFixedAmount() == null ? ZERO : rule.getFixedAmount()))
                .toList();
    }

    private boolean isConfiguredCustomRule(PricingRule rule) {
        return rule.getCategory() == PricingCategory.MEDIA
                && PROFILE.equalsIgnoreCase(rule.getPricingProfile())
                && CONFIGURED_COMPONENTS.contains(rule.getMediaComponent())
                && rule.getChecklistDefinitionId() == null;
    }

    private PricingRule includedRule(MediaPricingComponent component, BigDecimal amount, Integer quantity, int priority) {
        PricingRule rule = new PricingRule();
        rule.setCategory(PricingCategory.MEDIA);
        rule.setCalculationType(PricingCalculationType.FIXED);
        rule.setRuleKey(PROFILE + ":" + component.name());
        rule.setDescription("Yêu cầu tự nhập · " + component.name());
        rule.setFixedAmount(amount);
        rule.setPricingProfile(PROFILE);
        rule.setMediaComponent(component);
        rule.setIncludedQuantity(quantity);
        rule.setPriority(priority);
        rule.setEnabled(true);
        return rule;
    }

    private List<PricingRule> tierRules(MediaPricingComponent component,
            List<CustomerAddedChecklistPricingConfig.MediaTier> tiers, int priority) {
        List<PricingRule> result = new ArrayList<>();
        for (int index = 0; index < tiers.size(); index++) {
            CustomerAddedChecklistPricingConfig.MediaTier tier = tiers.get(index);
            PricingRule rule = new PricingRule();
            rule.setCategory(PricingCategory.MEDIA);
            rule.setCalculationType(PricingCalculationType.PER_BLOCK);
            rule.setRuleKey(PROFILE + ":" + component.name() + ":" + tier.fromQuantity());
            rule.setDescription("Yêu cầu tự nhập · " + component.name() + " · " + tierLabel(tier));
            rule.setMinValue(BigDecimal.valueOf(tier.fromQuantity() - 1L));
            rule.setMaxValue(tier.throughQuantity() == null ? null : BigDecimal.valueOf(tier.throughQuantity()));
            rule.setFixedAmount(tier.pricePerBlock());
            rule.setUnitSize(BigDecimal.valueOf(tier.blockSize()));
            rule.setPricingProfile(PROFILE);
            rule.setMediaComponent(component);
            rule.setRoundingMode(PricingRounding.CEILING);
            rule.setPriority(priority + index);
            rule.setEnabled(true);
            result.add(rule);
        }
        return result;
    }

    private String tierLabel(CustomerAddedChecklistPricingConfig.MediaTier tier) {
        return tier.throughQuantity() == null
                ? "từ " + tier.fromQuantity() + " trở lên"
                : tier.fromQuantity() + "–" + tier.throughQuantity();
    }

    private void validateTiers(List<CustomerAddedChecklistPricingConfig.MediaTier> tiers, String label) {
        if (tiers == null || tiers.isEmpty())
            throw new ApiException(ErrorCode.INVALID_REQUEST, "At least one " + label + " price tier is required");
        int nextQuantity = 1;
        for (int index = 0; index < tiers.size(); index++) {
            CustomerAddedChecklistPricingConfig.MediaTier tier = tiers.get(index);
            if (tier == null || tier.fromQuantity() == null || tier.blockSize() == null
                    || tier.pricePerBlock() == null || tier.fromQuantity() != nextQuantity
                    || tier.fromQuantity() < 1 || tier.fromQuantity() > 500
                    || tier.blockSize() < 1 || tier.blockSize() > 500
                    || tier.pricePerBlock().signum() < 0 || tier.pricePerBlock().scale() > 0) {
                throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "Invalid " + label + " tiers. Ranges must start at 1 and be contiguous.");
            }
            boolean last = index == tiers.size() - 1;
            if (tier.throughQuantity() == null) {
                if (!last) throw new ApiException(ErrorCode.INVALID_REQUEST,
                        "Only the last " + label + " tier may have no upper limit.");
            } else {
                if (tier.throughQuantity() < tier.fromQuantity() || tier.throughQuantity() > 500 || last)
                    throw new ApiException(ErrorCode.INVALID_REQUEST,
                            "The final " + label + " tier must be open ended and ranges must be valid.");
                nextQuantity = tier.throughQuantity() + 1;
            }
        }
        if (tiers.get(tiers.size() - 1).throughQuantity() != null)
            throw new ApiException(ErrorCode.INVALID_REQUEST,
                    "The final " + label + " tier must cover all remaining quantities.");
    }

    private PricingPolicy copyPolicy(PricingPolicy source) {
        PricingPolicy copy = new PricingPolicy();
        copy.setName(source.getName());
        copy.setCurrency(source.getCurrency());
        copy.setManagerMaxDiscountPercent(source.getManagerMaxDiscountPercent());
        copy.setManagerMaxMarkupPercent(source.getManagerMaxMarkupPercent());
        copy.setHighRiskDiscountPercent(source.getHighRiskDiscountPercent());
        copy.setMinimumPriceRatio(source.getMinimumPriceRatio());
        copy.setMinimumPrice(source.getMinimumPrice());
        return copy;
    }

    private PricingRule copyRule(PricingRule source) {
        PricingRule copy = new PricingRule();
        copy.setCategory(source.getCategory());
        copy.setCalculationType(source.getCalculationType());
        copy.setRuleKey(source.getRuleKey());
        copy.setDescription(source.getDescription());
        copy.setMinValue(source.getMinValue());
        copy.setMaxValue(source.getMaxValue());
        copy.setFixedAmount(source.getFixedAmount());
        copy.setBaseAmount(source.getBaseAmount());
        copy.setPercentage(source.getPercentage());
        copy.setUnitSize(source.getUnitSize());
        copy.setMultiplier(source.getMultiplier());
        copy.setPricingProfile(source.getPricingProfile());
        copy.setChecklistDefinitionId(source.getChecklistDefinitionId());
        copy.setMediaComponent(source.getMediaComponent());
        copy.setIncludedQuantity(source.getIncludedQuantity());
        copy.setRoundingMode(source.getRoundingMode());
        copy.setPriority(source.getPriority());
        copy.setEnabled(source.isEnabled());
        return copy;
    }
}
