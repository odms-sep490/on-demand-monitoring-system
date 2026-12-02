package com.ondemandmonitoring.pricing.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class CustomerAddedChecklistPricingConfig {
    private CustomerAddedChecklistPricingConfig() {}

    public record MediaTier(
            @NotNull @Min(1) @Max(500) Integer fromQuantity,
            @Min(1) @Max(500) Integer throughQuantity,
            @NotNull @Min(1) @Max(500) Integer blockSize,
            @NotNull @DecimalMin("0") @Digits(integer = 19, fraction = 0) BigDecimal pricePerBlock) {}

    public record Settings(
            int policyVersion,
            Instant effectiveFrom,
            BigDecimal basePrice,
            int includedAreaHa,
            BigDecimal extraAreaPricePerHa,
            int includedImages,
            int includedVideos,
            List<MediaTier> extraImageTiers,
            List<MediaTier> extraVideoTiers) {}

    public record Update(
            @NotNull @Min(1) Integer expectedPolicyVersion,
            @NotNull @DecimalMin("0") @Digits(integer = 19, fraction = 0) BigDecimal basePrice,
            @NotNull @Min(0) @Max(100_000) Integer includedAreaHa,
            @NotNull @DecimalMin("0") @Digits(integer = 19, fraction = 0) BigDecimal extraAreaPricePerHa,
            @NotNull @Min(0) @Max(500) Integer includedImages,
            @NotNull @Min(0) @Max(500) Integer includedVideos,
            @NotEmpty @Size(max = 50) List<@Valid MediaTier> extraImageTiers,
            @NotEmpty @Size(max = 50) List<@Valid MediaTier> extraVideoTiers) {}
}
