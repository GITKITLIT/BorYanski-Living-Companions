package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class GroqSttProviderTest {
    @Test
    void sendsMonoPcmWithSupportedMultipartFieldsAndRejectsInvalidResponses() throws Exception {
        var received = new AtomicReference<byte[]>();
        var authorization = new AtomicReference<String>();
        var contentType = new AtomicReference<String>();
        var result = new AtomicReference<>("{\"text\":\"  Привет, Боря!  \"}");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/openai/v1/audio/transcriptions", exchange -> {
            try (exchange) {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                received.set(exchange.getRequestBody().readAllBytes());
                byte[] response = result.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try (var transport = new ProviderHttp()) {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/openai/v1/audio/transcriptions");
            var provider = new GroqSttProvider(transport, endpoint, "fixture-only", "whisper-large-v3-turbo",
                    "ru", Duration.ofSeconds(3));
            byte[] samples = {1, 2, 3, 4};
            assertEquals("Привет, Боря!", provider.transcribe(samples));
            assertEquals("Bearer fixture-only", authorization.get());
            assertTrue(contentType.get().startsWith("multipart/form-data; boundary="));
            byte[] request = received.get();
            String body = new String(request, StandardCharsets.ISO_8859_1);
            assertTrue(body.contains("name=\"file\"; filename=\"speech.wav\""));
            assertTrue(body.contains("name=\"model\"\r\n\r\nwhisper-large-v3-turbo"));
            assertTrue(body.contains("name=\"language\"\r\n\r\nru"));
            assertTrue(body.contains("name=\"response_format\"\r\n\r\njson"));
            int start = body.indexOf("RIFF");
            var wav = ByteBuffer.wrap(request, start, 48).slice().order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(40, wav.getInt(4));
            assertEquals(1, wav.getShort(22));
            assertEquals(16_000, wav.getInt(24));
            assertEquals(16, wav.getShort(34));
            assertEquals(4, wav.getInt(40));
            assertArrayEquals(samples, java.util.Arrays.copyOfRange(request, start + 44, start + 48));
            result.set("{\"text\":23}");
            assertThrows(IOException.class, () -> provider.transcribe(samples));
            result.set("{\"text\":\" \"}");
            assertEquals("", provider.transcribe(samples));
            assertThrows(IllegalArgumentException.class, () -> provider.transcribe(new byte[3]));
        } finally {
            server.stop(0);
        }
    }
}
