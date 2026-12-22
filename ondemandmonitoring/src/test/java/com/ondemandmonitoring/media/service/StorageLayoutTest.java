package com.ondemandmonitoring.media.service;

import com.ondemandmonitoring.media.infrastructure.s3.AwsS3Properties;
import com.ondemandmonitoring.media.infrastructure.s3.S3ObjectStorageService;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageLayoutTest {
    private final StorageLayout old = StorageLayout.legacy("odms-server-demo/");
    private final StorageLayout next = new StorageLayout(true, old.legacy(), "", "drone-media", "orders", "contracts");

    @Test void rollbackKeepsBothGenerationsReadable() {
        assertEquals("odms-server-demo/staging/orders/", old.drafts().write());
        assertEquals("orders/staging/drafts/", next.drafts().write());
        assertEquals("orders/references/", next.references().write());
        assertEquals("orders/files/", next.files().write());
        assertEquals("contracts/templates/", next.templates().write());
        assertEquals("contracts/orders/", next.documents().write());
        for (StorageLayout reader : new StorageLayout[]{old, next}) {
            for (StorageLayout writer : new StorageLayout[]{old, next}) {
                assertTrue(reader.drafts().matches(writer.drafts().write()+"a", "a"));
                assertTrue(reader.references().matches(writer.references().write()+"b", "b"));
                assertTrue(reader.files().matches(writer.files().write()+"c", "c"));
                assertTrue(reader.templates().matches(writer.templates().write()+"d", "d"));
                assertTrue(reader.documents().matches(writer.documents().write()+"e", "e"));
                assertFalse(reader.files().matches(writer.files().write()+"c", "other"));
            }
        }
    }

    @Test void cleanupIsScopedByOwnerTypeAndVersion() {
        assertTrue(next.allowsCleanup("ORDER_FILE", "odms-server-demo/orders/files/id/x"));
        assertTrue(old.allowsCleanup("CONTRACT_DOCUMENT", "contracts/orders/o/a.pdf"));
        assertTrue(old.allowsCleanup("MEDIA_OBJECT", "drone-media/final/id/missions/m"));
        assertTrue(next.allowsCleanup("MEDIA_DERIVATIVE", "odms-server-demo/derived/id/photo"));
        assertFalse(next.allowsCleanup("MEDIA_OBJECT", "orders/files/id/x"));
        assertFalse(next.allowsCleanup("ORDER_FILE", "contracts/orders/o/a.pdf"));
        assertFalse(next.allowsCleanup("SERVICE_IMAGE", "devices/illustrations/a.jpg"));
        assertFalse(next.allowsCleanup("UNKNOWN", "orders/files/id/x"));
    }

    @Test void businessRoots() {
        assertEquals("drone-media", next.mediaBase());
        assertEquals("odms-server-demo", old.mediaBase());
        assertEquals("reports/inspections/", next.reports());
        assertEquals("services/illustrations/", next.illustrations());
        assertEquals("devices/maintenance/", next.maintenance());
        assertEquals("devices/illustrations/", next.deviceImages());
        assertEquals("diagnostics/media-probes", next.probes());
        assertEquals("payments/refund-receipts/", next.refunds());
        assertEquals("odms-server-demo/refund-receipts/", old.refunds());
        assertThrows(IllegalArgumentException.class, () -> new StorageLayout(true,"","","orders","orders","contracts"));
    }

    @Test void isolatedRunRejectsCrossBucketAndOtherRunsBeforeSdk() {
        var props = new AwsS3Properties();
        props.setRootPrefix("e2e/test1");
        props.setLayoutVersion("V2");
        props.setBucket("odms-monitoring-media");
        assertThrows(IllegalArgumentException.class, props::layout);
        String dev = "odms-monitoring-media-dev";
        props.setBucket(dev);
        var client = mock(S3Client.class);
        var storage = new S3ObjectStorageService(client, null, props);
        var paths = storage.layout();
        assertEquals("e2e/test1/drone-media", paths.mediaBase());
        assertEquals("e2e/test1/orders/files/", paths.files().write());
        assertFalse(paths.drafts().matches("staging/orders/x","x"));
        assertThrows(IllegalArgumentException.class, () -> storage.delete(dev, "orders/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.open(dev, "e2e/test12/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.copy(dev, "e2e/test1/x", "e2e/test1/../x"));
        assertThrows(IllegalArgumentException.class, () -> storage.inspect("other", "e2e/test1/x"));
        assertThrows(IllegalArgumentException.class, () -> storage.createPresignedGetUrl(dev, "orders/x"));
        assertThrows(IllegalArgumentException.class, () -> old.checkScope(dev,dev,"e2e/test1/x"));
        verifyNoInteractions(client);
    }
}
