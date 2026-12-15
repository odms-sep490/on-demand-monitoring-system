package com.ondemandmonitoring.geocoding.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.geocoding.dto.GeocodingSearchResponse;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
@Slf4j
public class GeocodingService {

    private static final Pattern LEADING_ADDRESS_NUMBER = Pattern.compile("^\\s*(\\d+)");
    private static final double LOCAL_GEO_MIN_SCORE = 72.0;

    RestTemplate restTemplate;
    ObjectMapper objectMapper = new ObjectMapper();

    private String localGeoBaseUrl() {
        String env = System.getenv("DESCRIPTION_AI_WORKER_URL");
        if (env != null && !env.isBlank()) {
            return env.replaceAll("/+$", "");
        }
        // The /geo endpoints are served by description_agent (see scripts/start-description-ai.ps1).
        return "http://127.0.0.1:8002";
    }

    public GeocodingSearchResponse search(String query) {
        if (query == null || query.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Address query is required");
        }

        String normalizedQuery = query.strip();

        // 1. Try local HCMC SQLite FTS5 + R-Tree GeoDB first (~5-35ms, no public API rate limits)
        GeocodingSearchResponse localHit = trySearchLocalHcmc(normalizedQuery);
        if (localHit != null) {
            return localHit;
        }

        // 2. Fallback to Nominatim -> ArcGIS for non-HCMC or out-of-index addresses
        try {
            return searchWithNominatim(normalizedQuery);
        } catch (ApiException exception) {
            if (exception.getErrorCode() == ErrorCode.RESOURCE_NOT_FOUND) {
                return searchWithArcGis(normalizedQuery);
            }
            throw exception;
        } catch (RestClientException exception) {
            log.warn("Nominatim geocoding failed, falling back to ArcGIS: {}", exception.getMessage());
            return searchWithArcGis(normalizedQuery);
        }
    }

    public JsonNode searchCandidates(String query, String district, int limit) {
        if (query == null || query.isBlank()) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "Address query is required");
        }
        int safeLimit = Math.max(1, Math.min(limit, 10));
        try {
            UriComponentsBuilder builder = UriComponentsBuilder
                    .fromUriString(localGeoBaseUrl() + "/geo/search")
                    .queryParam("q", query.strip())
                    .queryParam("limit", safeLimit);
            if (district != null && !district.isBlank()) {
                builder.queryParam("district", district.strip());
            }
            String body = restTemplate
                    .exchange(builder.build().toUriString(), HttpMethod.GET, HttpEntity.EMPTY, String.class)
                    .getBody();
            if (body != null && !body.isBlank()) {
                return objectMapper.readTree(body);
            }
        } catch (Exception exception) {
            log.debug("Local HCMC candidates lookup unavailable, falling back to single search: {}", exception.getMessage());
        }
        GeocodingSearchResponse single = search(query);
        return objectMapper.createObjectNode()
                .put("query", query.strip())
                .put("ambiguous", false)
                .set("candidates", objectMapper.createArrayNode().add(
                        objectMapper.createObjectNode()
                                .put("officialName", single.displayName())
                                .put("displayName", single.displayName())
                                .put("latitude", single.latitude())
                                .put("longitude", single.longitude())
                                .put("category", "fallback")
                                .put("confidence", 0.75)
                ));
    }

    private GeocodingSearchResponse trySearchLocalHcmc(String query) {
        try {
            String url = UriComponentsBuilder
                    .fromUriString(localGeoBaseUrl() + "/geo/search")
                    .queryParam("q", query)
                    .queryParam("limit", "3")
                    .build()
                    .toUriString();
            String body = restTemplate
                    .exchange(url, HttpMethod.GET, HttpEntity.EMPTY, String.class)
                    .getBody();
            if (body == null || body.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(body);
            JsonNode candidates = root.path("candidates");
            if (!candidates.isArray() || candidates.isEmpty()) {
                return null;
            }
            JsonNode top = candidates.get(0);
            double score = top.path("score").asDouble(0.0);
            if (score < LOCAL_GEO_MIN_SCORE) {
                return null;
            }
            double lat = top.path("latitude").asDouble(Double.NaN);
            double lon = top.path("longitude").asDouble(Double.NaN);
            if (!Double.isFinite(lat) || !Double.isFinite(lon)) {
                return null;
            }
            String displayName = top.path("displayName").asText(top.path("officialName").asText(query));
            return new GeocodingSearchResponse(lat, lon, displayName);
        } catch (Exception exception) {
            log.debug("Local HCMC GeoDB unavailable ({}), falling back to external geocoders", exception.getMessage());
            return null;
        }
    }

    public GeocodingSearchResponse reverse(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
            throw new ApiException(ErrorCode.INVALID_REQUEST, "GPS coordinates are invalid");
        }

        // 1. Try local HCMC GeoDB reverse geocoding first
        try {
            String localUrl = UriComponentsBuilder
                    .fromUriString(localGeoBaseUrl() + "/geo/reverse")
                    .queryParam("latitude", latitude)
                    .queryParam("longitude", longitude)
                    .build()
                    .toUriString();
            String localBody = restTemplate
                    .exchange(localUrl, HttpMethod.GET, HttpEntity.EMPTY, String.class)
                    .getBody();
            if (localBody != null && !localBody.isBlank()) {
                JsonNode node = objectMapper.readTree(localBody);
                String localDisplay = node.path("displayName").asText("");
                if (!localDisplay.isBlank()) {
                    return new GeocodingSearchResponse(latitude, longitude, localDisplay);
                }
            }
        } catch (Exception exception) {
            log.debug("Local HCMC reverse geocode unavailable, falling back to ArcGIS: {}", exception.getMessage());
        }

        String url = UriComponentsBuilder
                .fromUriString("https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/reverseGeocode")
                .queryParam("location", longitude + "," + latitude)
                .queryParam("f", "json")
                .queryParam("langCode", "vi")
                .build()
                .toUriString();

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCEPT, "application/json");
        headers.set(HttpHeaders.USER_AGENT, "OnDemandMonitor/1.0 (local development)");

        try {
            String body = restTemplate
                    .exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class)
                    .getBody();
            JsonNode root = objectMapper.readTree(body == null ? "{}" : body);
            JsonNode location = root.path("location");
            if (location.isMissingNode() || root.path("error").isObject()) {
                throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Không tìm thấy địa chỉ tại vị trí này.");
            }

            double resultLatitude = location.path("y").asDouble(latitude);
            double resultLongitude = location.path("x").asDouble(longitude);
            String displayName = reverseDisplayName(root, latitude, longitude);
            return new GeocodingSearchResponse(resultLatitude, resultLongitude, displayName);
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientException exception) {
            log.warn("ArcGIS reverse geocoding failed: {}", exception.getMessage());
            throw new ApiException(ErrorCode.INTERNAL_SERVER_ERROR, "Không thể kết nối dịch vụ tìm địa chỉ.");
        } catch (Exception exception) {
            throw new ApiException(ErrorCode.INTERNAL_SERVER_ERROR, "Không thể đọc kết quả tìm địa chỉ.");
        }
    }

    private GeocodingSearchResponse searchWithNominatim(String query) {
        String url = UriComponentsBuilder
                .fromUriString("https://nominatim.openstreetmap.org/search")
                .queryParam("q", query)
                .queryParam("format", "jsonv2")
                .queryParam("limit", "1")
                .queryParam("countrycodes", "vn")
                .build()
                .toUriString();

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCEPT, "application/json");
        headers.set(HttpHeaders.USER_AGENT, "OnDemandMonitor/1.0 (local development)");

        try {
            String body = restTemplate
                    .exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class)
                    .getBody();
            JsonNode results = objectMapper.readTree(body == null ? "[]" : body);
            requireResult(results);

            JsonNode first = results.get(0);
            double latitude = Double.parseDouble(first.path("lat").asText());
            double longitude = Double.parseDouble(first.path("lon").asText());
            String displayName = first.path("display_name").asText(query);
            return new GeocodingSearchResponse(latitude, longitude, displayName);
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ApiException(ErrorCode.INTERNAL_SERVER_ERROR, "Không thể đọc kết quả tìm địa chỉ.");
        }
    }

    private GeocodingSearchResponse searchWithArcGis(String query) {
        String url = UriComponentsBuilder
                .fromUriString("https://geocode.arcgis.com/arcgis/rest/services/World/GeocodeServer/findAddressCandidates")
                .queryParam("SingleLine", query)
                .queryParam("f", "json")
                .queryParam("maxLocations", "5")
                .queryParam("sourceCountry", "VNM")
                .queryParam("outFields", "Match_addr,Addr_type,Score")
                .build()
                .toUriString();

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ACCEPT, "application/json");
        headers.set(HttpHeaders.USER_AGENT, "OnDemandMonitor/1.0 (local development)");

        try {
            String body = restTemplate
                    .exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class)
                    .getBody();
            JsonNode candidates = objectMapper.readTree(body == null ? "{}" : body).path("candidates");
            requireResult(candidates);

            JsonNode best = chooseArcGisCandidate(query, candidates);
            JsonNode location = best.path("location");
            double latitude = location.path("y").asDouble();
            double longitude = location.path("x").asDouble();
            String displayName = best.path("address").asText(query);
            return new GeocodingSearchResponse(latitude, longitude, displayName);
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientException exception) {
            log.warn("ArcGIS geocoding failed: {}", exception.getMessage());
            throw new ApiException(ErrorCode.INTERNAL_SERVER_ERROR, "Không thể kết nối dịch vụ tìm địa chỉ.");
        } catch (Exception exception) {
            throw new ApiException(ErrorCode.INTERNAL_SERVER_ERROR, "Không thể đọc kết quả tìm địa chỉ.");
        }
    }

    private JsonNode chooseArcGisCandidate(String query, JsonNode candidates) {
        String requestedNumber = leadingAddressNumber(query);
        JsonNode fallback = candidates.get(0);
        JsonNode bestPoint = null;
        JsonNode bestNumberMatch = null;

        for (JsonNode candidate : candidates) {
            String address = candidate.path("address").asText("");
            String type = candidate.path("attributes").path("Addr_type").asText("");
            boolean pointAddress = "PointAddress".equalsIgnoreCase(type);
            boolean numberMatches = requestedNumber != null
                    && address.matches("(?i).*\\b" + Pattern.quote(requestedNumber) + "\\b.*");

            if (pointAddress && numberMatches) {
                return candidate;
            }
            if (numberMatches && bestNumberMatch == null) {
                bestNumberMatch = candidate;
            }
            if (pointAddress && bestPoint == null) {
                bestPoint = candidate;
            }
        }

        if (bestNumberMatch != null) {
            return bestNumberMatch;
        }
        if (bestPoint != null) {
            return bestPoint;
        }
        return fallback;
    }

    private String leadingAddressNumber(String query) {
        Matcher matcher = LEADING_ADDRESS_NUMBER.matcher(query);
        return matcher.find() ? matcher.group(1) : null;
    }

    private String reverseDisplayName(JsonNode root, double latitude, double longitude) {
        JsonNode address = root.path("address");
        String matchAddress = address.path("Match_addr").asText("");
        if (!matchAddress.isBlank()) {
            return matchAddress;
        }
        String longLabel = address.path("LongLabel").asText("");
        if (!longLabel.isBlank()) {
            return longLabel;
        }
        String shortLabel = address.path("ShortLabel").asText("");
        if (!shortLabel.isBlank()) {
            return shortLabel;
        }
        return latitude + ", " + longitude;
    }

    private void requireResult(JsonNode results) {
        if (!results.isArray() || results.isEmpty()) {
            throw new ApiException(ErrorCode.RESOURCE_NOT_FOUND, "Không tìm thấy địa chỉ này.");
        }
    }
}
