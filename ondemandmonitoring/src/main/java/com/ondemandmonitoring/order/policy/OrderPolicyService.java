package com.ondemandmonitoring.order.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
public class OrderPolicyService {
    public static final String CURRENT_VERSION = "2026-12-06";
    public record Section(String heading, List<String> paragraphs) {}
    public record Document(String title, List<Section> sections) {}
    public record Translation(Document terms, Document privacy) {}
    public record Bundle(String version, String effectiveDate, int retentionDays, Map<String, Translation> translations) {}
    public record Catalog(String version, String contentHash, String effectiveDate, int retentionDays, Map<String, Translation> translations) {}
    private final Clock clock;
    private final Bundle bundle;
    private final String snapshot;
    private final String contentHash;

    public OrderPolicyService(Clock clock) {
        this.clock = clock;
        var loaded = load(CURRENT_VERSION);
        bundle = loaded.bundle();
        snapshot = loaded.snapshot();
        contentHash = loaded.hash();
        if (bundle.retentionDays() != 30)
            throw new IllegalStateException("Policy retention does not match the supported order policy");
    }

    private record Loaded(Bundle bundle, String snapshot, String hash) {}

    private Loaded load(String version) {
        if (version == null || !version.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
            throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var resource = new ClassPathResource("order-policies/" + version + "/policies.json");
        if (!resource.exists()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        try (var input = resource.getInputStream()) {
            var mapper = new ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
            var loadedBundle = mapper.readValue(input, Bundle.class);
            if (!version.equals(loadedBundle.version())) throw new IllegalStateException("Policy version mismatch");
            var loadedSnapshot = mapper.writeValueAsString(loadedBundle);
            var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(loadedSnapshot.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            try (var pinned = new ClassPathResource("order-policies/" + version + "/content.sha256").getInputStream()) {
                String expected = new String(pinned.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII).trim();
                if (!hash.equals(expected)) throw new IllegalStateException("Policy content changed without a new version");
            }
            return new Loaded(loadedBundle, loadedSnapshot, hash);
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot load versioned order policies", exception);
        }
    }

    public Catalog version(String version) {
        if (CURRENT_VERSION.equals(version)) return current();
        var loaded = load(version);
        return new Catalog(loaded.bundle().version(), loaded.hash(), loaded.bundle().effectiveDate(),
                loaded.bundle().retentionDays(), loaded.bundle().translations());
    }

    public Catalog current() {
        return new Catalog(bundle.version(), contentHash, bundle.effectiveDate(), bundle.retentionDays(), bundle.translations());
    }

    public OrderPolicyAcceptance accept(OrderPolicyReference reference, String customerId) {
        if (reference == null || !bundle.version().equals(reference.version())
                || !contentHash.equals(reference.contentHash()) || !bundle.translations().containsKey(reference.locale() == null ? "" : reference.locale()))
            throw new ApiException(ErrorCode.ORDER_POLICY_CHANGED);
        if (customerId == null || customerId.isBlank()) throw new ApiException(ErrorCode.ACCESS_DENIED);
        return new OrderPolicyAcceptance(bundle.version(), contentHash, reference.locale(), customerId, Instant.now(clock), snapshot);
    }

    public byte[] pdf(String version, String locale, String document) {
        if (!version.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || !List.of("vi", "en").contains(locale)
                || !List.of("terms", "privacy").contains(document)) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        var resource = new ClassPathResource("order-policies/" + version + "/" + document + "-" + locale + ".pdf");
        if (!resource.exists()) throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND);
        try (var input = resource.getInputStream()) { return input.readAllBytes(); }
        catch (IOException exception) { throw new IllegalStateException("Cannot read policy PDF", exception); }
    }
}
