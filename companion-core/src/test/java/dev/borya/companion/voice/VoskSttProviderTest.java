package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class VoskSttProviderTest {
    @Test
    void sendsOnlyBoundedPcmToLoopbackAndReadsRussianText() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var received = new AtomicReference<byte[]>();
        var contentType = new AtomicReference<String>();
        var response = "привет боря".getBytes(StandardCharsets.UTF_8);
        server.createContext("/transcribe", exchange -> {
            try (exchange) {
                received.set(exchange.getRequestBody().readAllBytes());
                contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try (var provider = new VoskSttProvider(server.getAddress().getPort())) {
            var pcm = new byte[] { 1, -2, 0, 20 };
            assertEquals("привет боря", provider.transcribe(pcm));
            assertEquals("application/octet-stream", contentType.get());
            assertArrayEquals(pcm, received.get());
            assertThrows(IllegalArgumentException.class, () -> provider.transcribe(new byte[3]));
            assertThrows(IllegalArgumentException.class,
                    () -> provider.transcribe(new byte[SttProvider.MAX_CLIP_BYTES + 2]));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotFollowAnotherEndpoint() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var redirected = new AtomicInteger();
        server.createContext("/transcribe", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Location", "/redirected");
                exchange.sendResponseHeaders(307, -1);
            }
        });
        server.createContext("/redirected", exchange -> {
            try (exchange) {
                redirected.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try (var provider = new VoskSttProvider(server.getAddress().getPort())) {
            assertThrows(IOException.class, () -> provider.transcribe(new byte[4]));
            assertEquals(0, redirected.get());
        } finally {
            server.stop(0);
        }
    }
}
