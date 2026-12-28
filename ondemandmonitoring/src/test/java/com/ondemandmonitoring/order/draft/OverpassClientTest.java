package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OverpassClientTest {
  @Test
  void realHttpBoundedResponsesAndStatusCodes() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var response = new AtomicReference<>("{\"elements\":[]}");
    var query = new AtomicReference<String>();
    server.createContext(
        "/api",
        ex -> {
          query.set(
              URLDecoder.decode(
                  new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                  StandardCharsets.UTF_8));
          var text = response.get();
          int code = text.matches("[0-9]{3}") ? Integer.parseInt(text) : 200;
          ex.getResponseHeaders().add("Retry-After", "137");
          var bytes = text.getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(code, bytes.length);
          try (var out = ex.getResponseBody()) {
            out.write(bytes);
          }
        });
    server.start();
    var client =
        new OverpassClient("http://127.0.0.1:" + server.getAddress().getPort() + "/api", 1024);
    var cell = new OverpassClient.Cell(10600, 1000);
    try {
      assertTrue(client.fetch(cell, 3000).features().isEmpty());
      assertTrue(query.get().contains("[timeout:15]"));
      assertTrue(query.get().contains("pivot.cover"));
      for (var status : new int[] {429, 400, 401, 403, 500, 502, 503, 504}) {
        response.set(Integer.toString(status));
        var failure = assertThrows(OverpassClient.Failure.class, () -> client.fetch(cell, 3000));
        assertEquals(status, failure.status);
        assertEquals(status == 500 || status == 502 || status == 503, failure.retry);
        if (status == 429) assertEquals(137, failure.retryAfter);
      }
      response.set("x".repeat(1025));
      assertEquals(
          413, assertThrows(OverpassClient.Failure.class, () -> client.fetch(cell, 3000)).status);
      response.set("invalid");
      assertEquals(
          422, assertThrows(OverpassClient.Failure.class, () -> client.fetch(cell, 3000)).status);
    } finally {
      client.close();
      server.stop(0);
    }
  }
}
