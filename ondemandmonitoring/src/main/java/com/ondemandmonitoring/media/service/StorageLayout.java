package com.ondemandmonitoring.media.service;

import java.util.List;
import java.util.Objects;

/** Writes switch versions. Stored keys keep their identity across rollbacks. */
public record StorageLayout(boolean v2, String legacy, String root, String media, String orders,
                            String contracts) {
    public record Path(String write, List<String> readable) {
        public boolean matches(String key, String suffix) {
            return readable.stream().anyMatch(base -> (base + suffix).equals(key));
        }
        public String baseOf(String key) {
            return key == null ? null : readable.stream().filter(key::startsWith).findFirst().orElse(null);
        }
    }

    public StorageLayout {
        legacy = Objects.toString(legacy, "").strip().replaceAll("^/+|/+$", "");
        if (!root.isEmpty() && (!v2 || !root.matches("e2e/[A-Za-z0-9_-]{1,80}")))
            throw new IllegalArgumentException("E2E requires V2 and e2e/<run-id>");
        var names = List.of(media, orders, contracts, "services", "devices", "reports", "payments",
                "diagnostics", "e2e", "order-contracts", "contract-templates");
        if (names.stream().distinct().count() != names.size()
                || names.stream().anyMatch(n -> !n.matches("[a-z0-9][a-z0-9_-]{0,62}")))
            throw new IllegalArgumentException("Invalid or overlapping storage prefixes");
    }

    public static StorageLayout legacy(String prefix) {
        return new StorageLayout(false, prefix, "", "drone-media", "orders", "contracts");
    }

    public static StorageLayout of(IMediaObjectStorage storage) {
        if (storage == null) return legacy("");
        StorageLayout layout = storage.layout();
        return layout == null ? legacy(storage.prefix()) : layout;
    }

    private String old(String suffix) { return legacy.isEmpty() ? suffix : legacy + "/" + suffix; }
    private String scoped(String suffix) { return root.isEmpty() ? suffix : root + "/" + suffix; }
    private Path path(String original, String next) {
        String current = scoped(next);
        return new Path(v2 ? current : original,
                root.isEmpty() ? List.of(original, current) : List.of(current));
    }

    public String mediaBase() { return v2 ? scoped(media) : legacy; }
    public Path drafts() { return path(old("staging/orders/"), orders + "/staging/drafts/"); }
    public Path references() { return path(old("orders/"), orders + "/references/"); }
    public Path files() { return path(old("orders/files/"), orders + "/files/"); }
    public Path documents() { return path("order-contracts/orders/", contracts + "/orders/"); }
    public Path templates() { return path("order-contracts/templates/", contracts + "/templates/"); }
    public String deviceImages() { return path("device-illustrations/", "devices/illustrations/").write(); }
    public String maintenance() { return path("maintenance-evidence/", "devices/maintenance/").write(); }
    public String illustrations() { return path("service-illustrations/", "services/illustrations/").write(); }
    public String refunds() { return path(old("refund-receipts/"), "payments/refund-receipts/").write(); }
    public String reports() { return path(old("inspection-reports/"), "reports/inspections/").write(); }
    public String probes() { return scoped("diagnostics/media-probes"); }

    // Refuse unknown cleanup domains even if an outbox row contains a valid bucket and key.
    public boolean allowsCleanup(String guard, String key) {
        if (key == null) return false;
        return switch (guard) {
            case "MEDIA_OBJECT" -> mediaKey(key, "missions/") || mediaKey(key, "staging/missions/")
                    || mediaKey(key, "final/") || mediaKey(key, "derived/");
            case "MEDIA_DERIVATIVE" -> mediaKey(key, "derived/");
            case "MEDIA_PROBE" -> key.startsWith(probes() + "/")
                    || (root.isEmpty() && key.startsWith(old("diagnostics/media-probes/")));
            case "SERVICE_IMAGE" -> path("service-illustrations/", "services/illustrations/").baseOf(key) != null;
            case "ORDER_FILE" -> files().baseOf(key) != null;
            case "SCOPE_STAGING", "DRAFT_REFERENCE" -> drafts().baseOf(key) != null;
            case "CONTRACT_DOCUMENT", "CONTRACT_SUPERSEDED_SUBMISSION" -> documents().baseOf(key) != null;
            case "CONTRACT_TEMPLATE" -> templates().baseOf(key) != null
                    || (root.isEmpty() && key.startsWith("contract-templates/"));
            default -> false;
        };
    }

    private boolean mediaKey(String key, String suffix) {
        return path(old(suffix), media + "/" + suffix).baseOf(key) != null;
    }

    public void checkScope(String configured, String bucket, String key) {
        if (configured == null || configured.isBlank() || !configured.equals(bucket)
                || key == null || key.isBlank() || key.startsWith("/") || key.contains("\\")
                || key.contains("//") || java.util.Arrays.stream(key.split("/")).anyMatch(p -> p.equals(".") || p.equals(".."))
                || (root.isEmpty() ? key.startsWith("e2e/") : !key.startsWith(root + "/")))
            throw new IllegalArgumentException("Object outside configured storage scope");
    }
}
