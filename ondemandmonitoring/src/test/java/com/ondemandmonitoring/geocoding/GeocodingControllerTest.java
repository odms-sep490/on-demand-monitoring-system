package com.ondemandmonitoring.geocoding;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.geocoding.controller.GeocodingController;
import com.ondemandmonitoring.geocoding.service.GeocodingService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GeocodingControllerTest {

    @Test
    void candidatesAreReturnedAsPlainDataNotAJsonNodeBean() throws Exception {
        var service = mock(GeocodingService.class);
        when(service.searchCandidates("Võ Văn Ngân", null, 5)).thenReturn(
                new ObjectMapper().readTree("{\"candidates\":[{\"displayName\":\"Võ Văn Ngân\"}]}"));

        var data = new GeocodingController(service).candidates("Võ Văn Ngân", null, 5).getData();

        assertEquals(Map.of("candidates", List.of(Map.of("displayName", "Võ Văn Ngân"))), data);
    }
}
