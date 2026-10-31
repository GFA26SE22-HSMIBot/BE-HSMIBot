package com.hsmibot.media;

import com.hsmibot.media.service.SupabaseMediaStorage;
import com.hsmibot.media.service.SupabaseMediaStorage.Deletion;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

/** Storage delete against a loopback stand-in: only a confirmed deletion or a reported-missing object counts. */
class SupabaseMediaStorageDeleteTest {
    HttpServer server; final AtomicReference<String> seen = new AtomicReference<>();
    int status; String body;

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seen.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization") + " " + exchange.getRequestHeaders().getFirst("apikey"));
            var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start();
    }
    @AfterEach void stop() { server.stop(0); }
    SupabaseMediaStorage storage() { return new SupabaseMediaStorage("http://127.0.0.1:" + server.getAddress().getPort(), "service-key", "media"); }

    @Test void confirmedDeletionUsesTheObjectEndpointWithServiceCredentials() {
        status = 200; body = "{\"message\":\"Successfully deleted\"}";
        assertThat(storage().delete("media/house-1/robot-2/event-3/media-4/evidence-1.jpg")).isEqualTo(Deletion.DELETED);
        assertThat(seen.get()).isEqualTo("DELETE /storage/v1/object/media/media/house-1/robot-2/event-3/media-4/evidence-1.jpg Bearer service-key service-key");
    }
    @Test void aMissingObjectIsReportedAsAlreadyAbsentInBothStorageDialects() {
        status = 404; body = "{\"error\":\"not_found\"}";
        assertThat(storage().delete("a.jpg")).isEqualTo(Deletion.ALREADY_ABSENT);
        status = 400; body = "{\"statusCode\": \"404\",\"error\":\"not_found\",\"message\":\"Object not found\"}";
        assertThat(storage().delete("a.jpg")).isEqualTo(Deletion.ALREADY_ABSENT);
    }
    @Test void anyOtherAnswerFailsSoMetadataIsKept() {
        for (var answer : List.of(Map.entry(500, "{}"), Map.entry(403, "{\"statusCode\":\"403\"}"), Map.entry(400, "{\"statusCode\":\"400\"}"))) {
            status = answer.getKey(); body = answer.getValue();
            assertThatThrownBy(() -> storage().delete("a.jpg")).as(answer.toString()).isInstanceOf(RuntimeException.class);
        }
        assertThatThrownBy(() -> new SupabaseMediaStorage("", "", "media").delete("a.jpg")).isInstanceOf(IllegalStateException.class);
    }
}
