package com.ondemandmonitoring.media.service;

import com.ondemandmonitoring.media.infrastructure.s3.AwsS3Properties;
import com.ondemandmonitoring.media.infrastructure.s3.S3ObjectStorageService;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageLayoutTest {
    private final StorageLayout layout = new AwsS3Properties().layout();

    @Test void usesBusinessNamespacesWithoutAVersionSwitch() {
        assertEquals("orders/staging/drafts/", layout.drafts());
        assertEquals("orders/references/", layout.references());
        assertEquals("orders/files/", layout.files());
    }

    @Test void cleanupOnlyAcceptsCurrentOwnerNamespace() {
        assertFalse(layout.allowsCleanup("ORDER_FILE", "odms-server-demo/orders/files/id/x"));
        assertFalse(layout.allowsCleanup("CONTRACT_DOCUMENT", "order-contracts/orders/o/a.pdf"));
        assertFalse(layout.allowsCleanup("CONTRACT_TEMPLATE", "contract-templates/t/template.docx"));
        assertFalse(layout.allowsCleanup("MEDIA_PROBE", "drone-media/diagnostics/media-probes/a"));
        assertTrue(layout.allowsCleanup("MEDIA_OBJECT", "drone-media/final/id/missions/m"));
        assertFalse(layout.allowsCleanup("MEDIA_DERIVATIVE", "odms-server-demo/derived/id/photo"));
        assertFalse(layout.allowsCleanup("MEDIA_OBJECT", "orders/files/id/x"));
        assertFalse(layout.allowsCleanup("ORDER_FILE", "contracts/orders/o/a.pdf"));
        assertFalse(layout.allowsCleanup("SERVICE_IMAGE", "devices/illustrations/a.jpg"));
        assertFalse(layout.allowsCleanup("UNKNOWN", "orders/files/id/x"));
    }

    @Test void businessRoots() {
        assertEquals("drone-media", layout.mediaBase());
        assertEquals("reports/inspections/", layout.reports());
        assertEquals("services/illustrations/", layout.illustrations());
        assertEquals("devices/maintenance/", layout.maintenance());
        assertEquals("devices/illustrations/", layout.deviceImages());
        assertEquals("diagnostics/media-probes", layout.probes());
        assertEquals("payments/refund-receipts/", layout.refunds());
        assertThrows(IllegalArgumentException.class, () -> new StorageLayout("","orders","orders"));
    }

    @Test void isolatedRunRejectsCrossBucketAndOtherRunsBeforeSdk() {
        var props = new AwsS3Properties();
        props.setRootPrefix("e2e/test1");
        props.setBucket("odms-monitoring-media");
        assertThrows(IllegalArgumentException.class, props::layout);
        String dev = "odms-monitoring-media-dev";
        props.setBucket(dev);
        var client = mock(S3Client.class);
        var storage = new S3ObjectStorageService(client, null, props);
        var paths = storage.layout();
        assertEquals("e2e/test1/drone-media", paths.mediaBase());
        assertEquals("e2e/test1/orders/files/", paths.files());
        assertFalse(paths.allowsCleanup("DRAFT_REFERENCE", "staging/orders/x"));
        assertTrue(paths.allowsCleanup("DRAFT_REFERENCE", "e2e/test1/orders/staging/drafts/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.delete(dev, "orders/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.open(dev, "e2e/test12/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.copy(dev, "e2e/test1/x", "e2e/test1/../x"));
        assertThrows(IllegalArgumentException.class, () -> storage.inspect("other", "e2e/test1/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.createPresignedGetUrl(dev, "orders/x"));
        assertThrows(IllegalArgumentException.class, () -> layout.checkScope(dev,dev,"e2e/test1/x"));
        verifyNoInteractions(client);
    }
}
