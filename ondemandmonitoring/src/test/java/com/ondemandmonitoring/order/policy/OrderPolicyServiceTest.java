package com.ondemandmonitoring.order.policy;

import static org.assertj.core.api.Assertions.*;
import com.ondemandmonitoring.common.exception.ApiException;
import java.time.*;
import java.text.Normalizer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

class OrderPolicyServiceTest {
    final Instant acceptedAt = Instant.parse("2026-12-06T03:04:05Z");
    final OrderPolicyService service = new OrderPolicyService(Clock.fixed(acceptedAt, ZoneOffset.UTC));
    OrderPolicyReference reference() {
        var current = service.current();
        return new OrderPolicyReference(current.version(), current.contentHash(), "vi");
    }
    @Test void recordsServerTimestampIdentityAndTheExactVersionedContent() {
        var accepted = service.accept(reference(), "authenticated-customer");
        assertThat(accepted.getAcceptedBy()).isEqualTo("authenticated-customer");
        assertThat(accepted.getAcceptedAt()).isEqualTo(acceptedAt);
        assertThat(accepted.getVersion()).isEqualTo(service.current().version());
        assertThat(accepted.getContentHash()).hasSize(64);
        assertThat(accepted.getSnapshot()).contains("30", "Điều khoản sử dụng dịch vụ", "Chính sách xử lý dữ liệu");
    }
    @Test void rejectsMissingOrOutdatedConsentAndUnsupportedLanguage() {
        assertThatThrownBy(() -> service.accept(null, "customer")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.accept(new OrderPolicyReference("old", reference().contentHash(), "vi"), "customer")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.accept(new OrderPolicyReference(reference().version(), "tampered", "vi"), "customer")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.accept(new OrderPolicyReference(reference().version(), reference().contentHash(), "xx"), "customer")).isInstanceOf(ApiException.class);
    }
    @Test void requiresAnAuthenticatedAccountForTheAcceptanceRecord() {
        assertThatThrownBy(() -> service.accept(reference(), null)).isInstanceOf(ApiException.class);
    }
    @Test void pdfsContainTheSameTextAsTheReadablePolicyDocuments() throws Exception {
        for (var translation : service.current().translations().entrySet()) {
            var documents = java.util.Map.of("terms", translation.getValue().terms(), "privacy", translation.getValue().privacy());
            for (var document : documents.entrySet()) {
                try (var pdf = Loader.loadPDF(service.pdf(reference().version(), translation.getKey(), document.getKey()))) {
                    String text = normalize(new PDFTextStripper().getText(pdf));
                    assertThat(text).contains(normalize(document.getValue().title()));
                    for (var section : document.getValue().sections()) {
                        assertThat(text).contains(normalize(section.heading()));
                        for (var paragraph : section.paragraphs()) assertThat(text).contains(normalize(paragraph));
                    }
                }
            }
        }
    }
    @Test void pdfPathsAreStrictlyValidated() {
        assertThatThrownBy(() -> service.pdf("../secret", "vi", "terms")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.pdf(reference().version(), "../../", "terms")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.pdf(reference().version(), "vi", "unknown")).isInstanceOf(ApiException.class);
    }
    @Test void catalogUsesTheExistingFixedThirtyDayRetentionRule() {
        assertThat(service.current().retentionDays()).isEqualTo(30);
        var validator = new com.ondemandmonitoring.order.validation.AllowedRetentionDaysValidator();
        assertThat(validator.isValid(service.current().retentionDays(), null)).isTrue();
    }
    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).replaceAll("\\s+", " ").trim();
    }
}
