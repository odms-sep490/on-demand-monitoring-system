package com.ondemandmonitoring.media.service;

import java.util.List;

/** Shared S3 namespaces. Only isolated test runs may use a root prefix. */
public record StorageLayout(String root, String media, String orders) {
    public static final StorageLayout DEFAULT = new StorageLayout("", "drone-media", "orders");

    public StorageLayout {
        if (!root.isEmpty() && !root.matches("e2e/[A-Za-z0-9_-]{1,80}"))
            throw new IllegalArgumentException("E2E requires e2e/<run-id>");
        var names = List.of(media, orders, "contracts", "services", "devices", "reports", "payments",
                "users", "diagnostics", "e2e", "order-contracts", "contract-templates");
        if (names.stream().distinct().count() != names.size()
                || names.stream().anyMatch(n -> !n.matches("[a-z0-9][a-z0-9_-]{0,62}")))
            throw new IllegalArgumentException("Invalid or overlapping storage prefixes");
    }

    public static StorageLayout of(IMediaObjectStorage storage) {
        StorageLayout layout = storage.layout();
        return layout == null ? DEFAULT : layout;
    }

    private String scoped(String suffix) { return root.isEmpty() ? suffix : root + "/" + suffix; }

    public String mediaBase() { return scoped(media); }
    public String drafts() { return scoped(orders + "/staging/drafts/"); }
    public String references() { return scoped(orders + "/references/"); }
    public String files() { return scoped(orders + "/files/"); }
    public String deviceImages() { return scoped("devices/illustrations/"); }
    public String maintenance() { return scoped("devices/maintenance/"); }
    public String avatars() { return scoped("users/avatars/"); }
    public String illustrations() { return scoped("services/illustrations/"); }
    public String refunds() { return scoped("payments/refund-receipts/"); }
    public String reports() { return scoped("reports/inspections/"); }
    public String probes() { return scoped("diagnostics/media-probes"); }

    public boolean allowsCleanup(String guard, String key) {
        if (key == null || guard == null) return false;
        String base = mediaBase() + "/";
        return switch (guard) {
            case "MEDIA_OBJECT" -> key.startsWith(base + "missions/") || key.startsWith(base + "staging/missions/")
                    || key.startsWith(base + "final/") || key.startsWith(base + "derived/");
            case "MEDIA_DERIVATIVE" -> key.startsWith(base + "derived/");
            case "MEDIA_PROBE" -> key.startsWith(probes() + "/");
            case "USER_AVATAR" -> key.startsWith(avatars());
            case "SERVICE_IMAGE" -> key.startsWith(illustrations());
            case "ORDER_FILE" -> key.startsWith(files());
            case "SCOPE_STAGING", "DRAFT_REFERENCE" -> key.startsWith(drafts());
            default -> false;
        };
    }

    public void checkScope(String configured, String bucket, String key) {
        if (configured == null || configured.isBlank() || !configured.equals(bucket)
                || key == null || key.isBlank() || key.startsWith("/") || key.contains("\\")
                || key.contains("//") || java.util.Arrays.stream(key.split("/")).anyMatch(p -> p.equals(".") || p.equals(".."))
                || (root.isEmpty() ? key.startsWith("e2e/") : !key.startsWith(root + "/")))
            throw new IllegalArgumentException("Object outside configured storage scope");
    }
}
