package com.ondemandmonitoring.contract.dto;

import java.math.BigDecimal;

/** Verified payment context for the pre-confirmation cancellation form. */
public record ContractCancellationContext(BigDecimal depositPaid) {}
