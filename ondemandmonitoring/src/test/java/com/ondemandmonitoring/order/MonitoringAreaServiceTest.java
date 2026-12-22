package com.ondemandmonitoring.order;

import com.ondemandmonitoring.flightarea.client.MinistryFlightBanClient;
import com.ondemandmonitoring.flightarea.dto.FlightAreaAssessmentResponse.MinistryFlightBan;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.order.util.GeoReader;
import com.ondemandmonitoring.review.domain.ReviewRegionPolicy;
import com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.io.WKTReader;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitoringAreaServiceTest {
    final ReviewRegionPolicyRepository regions = mock(ReviewRegionPolicyRepository.class);
    final MinistryFlightBanClient client = mock(MinistryFlightBanClient.class);
    final MonitoringAreaService service = new MonitoringAreaService(regions, client);

    private Polygon polygon(String vertices) throws Exception {
        return (Polygon) new WKTReader().read("POLYGON ((" + vertices + "))");
    }

    private ReviewRegionPolicy region(String vertices) throws Exception {
        var region = new ReviewRegionPolicy();
        region.setServiceArea(polygon(vertices));
        return region;
    }

    @Test void invalidBoundaryAndCrossRegionAreBlockedBeforeLookup() throws Exception {
        var left = region("0 0,1 0,1 2,0 2,0 0");
        var right = region("1 0,2 0,2 2,1 2,1 0");
        when(regions.findAllByActiveTrueOrderByPriorityDescCodeAsc()).thenReturn(List.of(left,right));
        assertEquals("BLOCKED",service.preview(GeoReader.toCoverageArea(polygon("0 0,2 2,2 0,0 2,0 0"))).status());
        assertEquals("BLOCKED",service.check(polygon("0 0,2 0,2 2,0 2,0 0")).status());
        assertFalse(service.check(polygon("0 0,3 0,3 2,0 2,0 0")).outside().isEmpty());
        verifyNoInteractions(client);
    }

    @Test void boundsAreInclusiveAndPolicyIsReadAgain() throws Exception {
        var r = region("0 0,3 0,3 3,0 3,0 0");
        var shape = polygon("0 0,3 0,3 1,1 1,1 3,0 3,0 0");
        when(regions.findAllByActiveTrueOrderByPriorityDescCodeAsc()).thenReturn(List.of(r));
        when(regions.measureSquareMeters(anyString())).thenReturn(24.9,25d,1000000d,1000000.1,25d);
        when(client.checkPolygon(any())).thenReturn(new MinistryFlightBan(true,25d,0d,25d,List.of(),"",null));
        assertEquals("BLOCKED",service.check(shape).status());
        var result = service.check(shape);
        assertEquals("VALID",result.status());
        var center = result.representativePoint();
        assertTrue(shape.contains(GeoReader.createPoint(center.longitude(),center.latitude())));
        assertEquals("VALID",service.check(shape).status());
        assertEquals("BLOCKED",service.check(shape).status());
        r.setMinMonitoringAreaM2(30);
        assertThrows(com.ondemandmonitoring.common.exception.ApiException.class, () -> service.check(shape).warning());
        verify(client,times(2)).checkPolygon(any());
    }

    @Test void warningsDoNotApproveOrRejectTheOrder() throws Exception {
        var r = region("0 0,3 0,3 3,0 3,0 0");
        when(regions.findAllByActiveTrueOrderByPriorityDescCodeAsc()).thenReturn(List.of(r));
        when(regions.measureSquareMeters(anyString())).thenReturn(100d);
        when(client.checkPolygon(any())).thenReturn(new MinistryFlightBan(false,null,null,null,List.of(),"","OFFLINE"),
                new MinistryFlightBan(true,100d,50d,50d,List.of(),"",null));
        assertEquals("UNVERIFIED",service.check(r.getServiceArea()).warning());
        assertEquals("RESTRICTED",service.check(r.getServiceArea()).warning());
    }
}
