package com.ondemandmonitoring.finance.mapper;

import com.ondemandmonitoring.finance.domain.*;
import com.ondemandmonitoring.finance.dto.*;
import java.util.Comparator;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import com.ondemandmonitoring.order.domain.OrderChecklistItem;
import com.ondemandmonitoring.order.enums.OrderChecklistSourceType;
import com.ondemandmonitoring.order.objectservice.OrderServiceReader;
import com.ondemandmonitoring.finance.enums.QuoteItemType;
import java.util.UUID;

public final class FinanceMapper {
    private FinanceMapper() {}

    public static QuoteResponse quote(Quote quote) {
        return new QuoteResponse(quote.getId(), quote.getOrder().getId(), quote.getQuoteVersion(), quote.getStatus(),
                quote.getPackagePrice(), quote.getAdditionalAmount(), quote.getDiscountAmount(),
                quote.getAdjustmentAmount(), quote.getTotalAmount(), quote.getManagerNote(),
                quote.getApprovedBy() == null ? null : quote.getApprovedBy().getFullName(),
                quote.getApprovedAt(), quote.getAcceptedAt(), quote.getItems().stream()
                .sorted(Comparator.comparingInt(QuoteItem::getDisplayOrder)).map(FinanceMapper::quoteItem).toList(),
                quote.getPricingPolicyId(), quote.getPricingPolicyVersion(), quote.getSystemCalculatedAmount(),
                quote.getManagerAdjustmentAmount(), quote.getAdjustmentType(), quote.getAdjustmentReason(),
                quote.getAdjustmentRequestedBy() == null ? null : quote.getAdjustmentRequestedBy().getId(),
                quote.getAdjustmentRequestedBy() == null ? null : quote.getAdjustmentRequestedBy().getFullName(),
                quote.getAdjustmentRequestedAt(), quote.getPricingApprovalStatus(),
                quote.getPricingApprovedBy() == null ? null : quote.getPricingApprovedBy().getFullName(),
                quote.getPricingApprovedAt(), quote.getPricingApprovalNote(), quote.getPricingRevision(),
                quote.getPricingRiskFlags() == null ? List.of() : quote.getPricingRiskFlags(),
                quote.getChecklistRevision(), quote.getChecklistGuidanceSnapshot(), quote.getExpiresAt());
    }

    public static QuoteItemResponse quoteItem(QuoteItem item) {
        return new QuoteItemResponse(item.getId(), item.getOrderChecklistItem() == null ? null : item.getOrderChecklistItem().getId(),
                item.getType(), item.getDescription(), item.getQuantity(), item.getUnitPrice(), item.getAmount(), item.getDisplayOrder());
    }

    public static CustomerQuoteResponse customerQuote(Quote quote) {
        return customerQuote(quote, Map.of());
    }

    public static CustomerQuoteResponse customerQuote(Quote quote, Map<UUID, String> objectNames) {
        if (OrderServiceReader.multiple(quote.getOrder())) {
            return objectBasedCustomerQuote(quote, objectNames == null ? Map.of() : objectNames);
        }
        List<QuoteItemResponse> safeItems = new ArrayList<>();
        Map<String, OrderChecklistItem> additional = new LinkedHashMap<>();
        for (QuoteItem line : quote.getItems().stream().sorted(Comparator.comparingInt(QuoteItem::getDisplayOrder)).toList()) {
            OrderChecklistItem item = line.getOrderChecklistItem();
            if (item != null && item.getSourceType() != OrderChecklistSourceType.SERVICE_TEMPLATE) {
                additional.putIfAbsent(item.getId(), item);
                continue;
            }
            safeItems.add(quoteItem(line));
        }
        BigDecimal approvedAdditional = BigDecimal.ZERO;
        for (OrderChecklistItem item : additional.values()) {
            BigDecimal amount = item.getFinalAmount() == null ? BigDecimal.ZERO : item.getFinalAmount();
            approvedAdditional = approvedAdditional.add(amount);
            safeItems.add(new QuoteItemResponse("additional-" + item.getId(), item.getId(), QuoteItemType.ADDITIONAL,
                    item.getContent(), BigDecimal.ONE, amount, amount, safeItems.size()));
        }
        BigDecimal estimatedBase = quote.getTotalAmount().subtract(approvedAdditional);
        return new CustomerQuoteResponse(quote.getId(), quote.getOrder().getId(), quote.getQuoteVersion(), quote.getStatus(),
                estimatedBase, approvedAdditional, quote.getTotalAmount(), true,
                quote.getApprovedAt(), quote.getAcceptedAt(), quote.getExpiresAt(), List.copyOf(safeItems),
                quote.getChecklistRevision(), quote.getChecklistGuidanceSnapshot(),
                quote.getOrder().getCancellationReason() == null ? null : quote.getOrder().getCancellationReason().name());
    }

    /**
     * Exposes itemized, customer-safe BOQ lines grouped by monitoring object and checklist item for
     * {@code OBJECT_SERVICES} orders while folding any internal manager price overrides silently.
     */
    private static CustomerQuoteResponse objectBasedCustomerQuote(Quote quote, Map<UUID, String> objectNames) {
        List<QuoteItem> sorted = quote.getItems().stream()
                .sorted(Comparator.comparingInt(QuoteItem::getDisplayOrder))
                .toList();
        Map<String, List<QuoteItem>> byChecklist = new LinkedHashMap<>();
        List<QuoteItem> orderLevel = new ArrayList<>();
        for (QuoteItem line : sorted) {
            OrderChecklistItem item = line.getOrderChecklistItem();
            if (item == null) {
                orderLevel.add(line);
                continue;
            }
            byChecklist.computeIfAbsent(item.getId(), ignored -> new ArrayList<>()).add(line);
        }

        List<QuoteItemResponse> safeItems = new ArrayList<>();
        BigDecimal checklistTotal = BigDecimal.ZERO;
        for (List<QuoteItem> group : byChecklist.values()) {
            OrderChecklistItem item = group.getFirst().getOrderChecklistItem();
            UUID objUuid = item.getObjectId();
            String objectId = objUuid == null ? null : objUuid.toString();
            String objectName = objUuid == null ? null : objectNames.get(objUuid);
            List<QuoteItem> componentLines = group.stream()
                    .filter(line -> line.getType() != QuoteItemType.MANAGER_ADJUSTMENT)
                    .toList();
            BigDecimal approvedItemTotal = item.getFinalAmount() != null ? item.getFinalAmount() : sumAmounts(group);
            checklistTotal = checklistTotal.add(approvedItemTotal);
            appendChecklistSafeLines(safeItems, item, componentLines, approvedItemTotal, objectId, objectName);
        }

        for (QuoteItem line : orderLevel) {
            safeItems.add(new QuoteItemResponse(line.getId(), null, line.getType(),
                    line.getDescription(), line.getQuantity(), line.getUnitPrice(),
                    line.getAmount(), safeItems.size(), null, null));
        }

        BigDecimal orderLevelTotal = quote.getTotalAmount().subtract(checklistTotal);
        return new CustomerQuoteResponse(quote.getId(), quote.getOrder().getId(), quote.getQuoteVersion(), quote.getStatus(),
                orderLevelTotal, checklistTotal, quote.getTotalAmount(), true,
                quote.getApprovedAt(), quote.getAcceptedAt(), quote.getExpiresAt(), List.copyOf(safeItems),
                quote.getChecklistRevision(), quote.getChecklistGuidanceSnapshot(),
                quote.getOrder().getCancellationReason() == null ? null : quote.getOrder().getCancellationReason().name());
    }

    private static void appendChecklistSafeLines(List<QuoteItemResponse> out, OrderChecklistItem item,
            List<QuoteItem> componentLines, BigDecimal approvedItemTotal, String objectId, String objectName) {
        if (componentLines.isEmpty()) {
            out.add(new QuoteItemResponse("item-" + item.getId(), item.getId(), QuoteItemType.CHECKLIST,
                    item.getContent(), BigDecimal.ONE, approvedItemTotal, approvedItemTotal, out.size(),
                    objectId, objectName));
            return;
        }
        BigDecimal componentSum = sumAmounts(componentLines);
        BigDecimal diff = approvedItemTotal.subtract(componentSum);
        if (diff.signum() == 0) {
            for (QuoteItem line : componentLines) {
                out.add(new QuoteItemResponse(line.getId(), item.getId(), line.getType(), line.getDescription(),
                        line.getQuantity(), line.getUnitPrice(), line.getAmount(), out.size(), objectId, objectName));
            }
            return;
        }
        int baseIdx = -1;
        for (int i = 0; i < componentLines.size(); i++) {
            if (componentLines.get(i).getType() == QuoteItemType.CHECKLIST) {
                baseIdx = i;
                break;
            }
        }
        if (baseIdx >= 0) {
            QuoteItem baseLine = componentLines.get(baseIdx);
            BigDecimal qty = baseLine.getQuantity();
            BigDecimal baseAmount = baseLine.getAmount() == null ? BigDecimal.ZERO : baseLine.getAmount();
            BigDecimal adjustedBase = baseAmount.add(diff);
            if ((qty == null || qty.compareTo(BigDecimal.ONE) == 0) && adjustedBase.signum() >= 0) {
                for (int i = 0; i < componentLines.size(); i++) {
                    QuoteItem line = componentLines.get(i);
                    BigDecimal unit = i == baseIdx ? adjustedBase : line.getUnitPrice();
                    BigDecimal amount = i == baseIdx ? adjustedBase : line.getAmount();
                    out.add(new QuoteItemResponse(line.getId(), item.getId(), line.getType(), line.getDescription(),
                            line.getQuantity(), unit, amount, out.size(), objectId, objectName));
                }
                return;
            }
        }
        out.add(new QuoteItemResponse("item-" + item.getId(), item.getId(), QuoteItemType.CHECKLIST,
                item.getContent(), BigDecimal.ONE, approvedItemTotal, approvedItemTotal, out.size(),
                objectId, objectName));
    }

    private static BigDecimal sumAmounts(List<QuoteItem> lines) {
        return lines.stream()
                .map(QuoteItem::getAmount)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public static InvoiceResponse invoice(Invoice invoice) {
        return new InvoiceResponse(invoice.getId(), invoice.getInvoiceNumber(), invoice.getOrder().getId(),
                invoice.getQuote().getId(), invoice.getTotalAmount(), invoice.getDepositAmount(),
                invoice.getPaidAmount(), invoice.getRemainingAmount(), invoice.getStatus(),
                invoice.effectiveDepositStatus(), invoice.getIssuedAt(),
                invoice.getDepositExpiresAt(),
                invoice.getOrder().getCancellationReason() == null ? null : invoice.getOrder().getCancellationReason().name());
    }

    public static PaymentResponse payment(Payment payment) {
        return new PaymentResponse(payment.getId(), payment.getInvoice().getId(), payment.getPaymentCode(),
                payment.getPaymentType(), payment.getMissionPaymentMilestone() == null
                        ? null : payment.getMissionPaymentMilestone().getId(),
                payment.getAmount(), payment.getCurrency(), payment.getStatus(),
                payment.getProvider(), payment.getPaymentUrl(), payment.getTransactionReference(),
                payment.getProviderTransactionId(), payment.getPaidAt());
    }
}
