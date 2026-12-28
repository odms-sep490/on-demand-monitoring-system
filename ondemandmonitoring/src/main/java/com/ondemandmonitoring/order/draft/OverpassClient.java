package com.ondemandmonitoring.order.draft;

import jakarta.annotation.PreDestroy;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.locationtech.jts.geom.Envelope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnExpression(
    "${odms.objects.admin-enabled:false} or ${odms.objects.wizard-enabled:false}")
public class OverpassClient {
  record Cell(int x, int y) {
    String key() {
      return "v1:" + x + ":" + y;
    }

    String query() {
      String box =
          String.format(
              Locale.ROOT,
              "(%.5f,%.5f,%.5f,%.5f)",
              y / 100d - .001,
              x / 100d - .001,
              (y + 1) / 100d + .001,
              (x + 1) / 100d + .001);
      String center = String.format(Locale.ROOT, "(%.5f,%.5f)", (y + .5) / 100d, (x + .5) / 100d);
      String tags =
          "[~\"^(building|building:part|landuse|leisure|natural|amenity|man_made)$\"~\".\"]";
      return "[out:json][timeout:15];is_in"
          + center
          + "->.cover;(way"
          + tags
          + box
          + ";rel[type=multipolygon]"
          + tags
          + box
          + ";way(pivot.cover)"
          + tags
          + ";rel(pivot.cover)[type=multipolygon]"
          + tags
          + ";);out geom 2001;";
    }

    static List<Cell> cells(Envelope e, int max) {
      var result = new ArrayList<Cell>();
      for (int x = (int) Math.floor(e.getMinX() * 100); x < Math.ceil(e.getMaxX() * 100); x++)
        for (int y = (int) Math.floor(e.getMinY() * 100); y < Math.ceil(e.getMaxY() * 100); y++) {
          if (result.size() >= max) return List.of();
          result.add(new Cell(x, y));
        }
      return result;
    }
  }

  static final class Failure extends Exception {
    final int status;
    final long retryAfter;
    final boolean retry;

    Failure(int code, long after, boolean retry) {
      status = code;
      retryAfter = after;
      this.retry = retry;
    }
  }

  private final URI endpoint;
  private final int cap;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  public OverpassClient(
      @Value("${OSM_OVERPASS_URL:https://overpass-api.de/api/interpreter}") String url,
      @Value("${OSM_OVERPASS_MAX_BYTES:8388608}") int cap) {
    endpoint = URI.create(url);
    this.cap = Math.clamp(cap, 1024, 16777216);
  }

  static long delay(String header) {
    try {
      return Math.clamp(Long.parseLong(header), 30L, 86400L);
    } catch (Exception ignore) {
      try {
        return Math.clamp(
            Duration.between(
                        Instant.now(),
                        ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME))
                    .toSeconds()
                + 1,
            30L,
            86400L);
      } catch (Exception ignored) {
        return 60;
      }
    }
  }

  OsmFeatures.Data fetch(Cell cell, long millis) throws Failure, InterruptedException {
    long timeout = Math.min(millis, 25000);
    if (timeout < 1) throw new Failure(408, 30, false);
    var req =
        HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofMillis(timeout))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", "ODMS/2.0 (https://odms.duckdns.org)")
            .header("Accept-Encoding", "identity")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "data=" + URLEncoder.encode(cell.query(), StandardCharsets.UTF_8)))
            .build();
    var start = System.nanoTime();
    try {
      var res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
      try (var input = res.body()) {
        var code = res.statusCode();
        if (code != 200)
          throw new Failure(
              code,
              code == 429 ? delay(res.headers().firstValue("Retry-After").orElse("")) : 30,
              Set.of(500, 502, 503).contains(code));
        var read =
            CompletableFuture.supplyAsync(
                () -> {
                  try {
                    return input.readNBytes(cap + 1);
                  } catch (IOException e) {
                    throw new UncheckedIOException(e);
                  }
                },
                Thread::startVirtualThread);
        var bytes =
            read.get(
                Math.max(1, timeout - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)),
                TimeUnit.MILLISECONDS);
        if (bytes.length > cap) throw new Failure(413, 30, false);
        try {
          return OsmFeatures.parse(bytes);
        } catch (IOException | RuntimeException e) {
          throw new Failure(422, 30, false);
        }
      }
    } catch (HttpConnectTimeoutException | ConnectException e) {
      throw new Failure(503, 30, true);
    } catch (IOException | TimeoutException | ExecutionException e) {
      throw new Failure(504, 30, false);
    }
  }

  @PreDestroy
  public void close() {
    http.shutdownNow();
  }
}
