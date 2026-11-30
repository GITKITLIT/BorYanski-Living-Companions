package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.AiProvider.Scope;
import dev.borya.companion.net.ProviderHttp;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ElevenLabsTtsProviderTest {
    @TempDir Path directory;

    @Test
    void requiresConsentAndFallsBackAfterQuotaErrorWithPersistentReservations() throws Exception {
        var received = new AtomicInteger();
        var key = new AtomicReference<String>();
        var query = new AtomicReference<String>();
        var body = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/text-to-speech/test_voice", exchange -> {
            try {
                received.incrementAndGet();
                key.set(exchange.getRequestHeaders().getFirst("xi-api-key"));
                query.set(exchange.getRequestURI().getQuery());
                body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(429, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
        int cap = 6;
        Path ledger = directory.resolve("voice-budget");
        try (var transport = new ProviderHttp()) {
            var cloud = new ElevenLabsTtsProvider(transport, URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "fixture-key", new CharacterBudget(ledger, cap));
            var localCalls = new AtomicInteger();
            var local = new TtsProvider() {
                @Override public String id() { return "piper"; }
                @Override public Scope scope() { return Scope.LOCAL; }
                @Override public PcmAudio synthesize(Voice voice, String text) {
                    localCalls.incrementAndGet();
                    return new PcmAudio(16_000, new byte[128]);
                }
            };
            var voices = List.of(new TtsProvider.Voice("elevenlabs", "test_voice", Language.RU, OptionalInt.empty(), 1),
                    new TtsProvider.Voice("piper", "test_ru", Language.RU, OptionalInt.empty(), 1));
            var settings = new SpeechService.Settings(voices, 0.75, 32);
            try (var service = new SpeechService(1, 1, List.of(cloud, local))) {
                var listener = Optional.of(UUID.randomUUID());
                UUID companion = UUID.randomUUID();
                assertTrue(service.render(companion, listener, Language.RU, "Привет", settings, false, false)
                        .get(3, TimeUnit.SECONDS).audio().isPresent());
                assertEquals(0, received.get());
                assertTrue(service.render(companion, listener, Language.RU, "Привет", settings, false, true)
                        .get(3, TimeUnit.SECONDS).audio().isPresent());
                assertEquals(1, received.get());
                assertTrue(service.render(companion, listener, Language.RU, "Привет", settings, false, true)
                        .get(3, TimeUnit.SECONDS).audio().isPresent());
                assertEquals(1, received.get());
                assertEquals(3, localCalls.get());
                assertEquals("fixture-key", key.get());
                assertEquals("output_format=pcm_16000", query.get());
                assertTrue(body.get().contains("Привет"));
                assertFalse(new CharacterBudget(ledger, cap).reserve(1));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void blockedSecondCallNeverReachesTheProviderAfterAnHttpFailure() throws Exception {
        var received = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/text-to-speech/test_voice", exchange -> {
            try (exchange) {
                received.incrementAndGet();
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        try (var transport = new ProviderHttp()) {
            var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var budget = new CharacterBudget(directory.resolve("money"), 500, new CharacterBudget.Spending(50, 50));
            var game = new ElevenLabsTtsProvider(transport, origin, "fixture-key", budget);
            var previewBudget = new CharacterBudget(directory.resolve("money"), 500, new CharacterBudget.Spending(50, 50));
            var preview = new ElevenLabsTtsProvider(transport, origin, "fixture-key", previewBudget);
            var voice = new TtsProvider.Voice("elevenlabs", "test_voice", Language.EN, OptionalInt.empty(), 1);
            assertEquals(503, assertThrows(ProviderHttp.StatusException.class, () -> game.synthesize(voice, "Hi")).status());
            assertThrows(CharacterBudget.LimitException.class, () -> preview.synthesize(voice, "Preview"));
            assertEquals(1, received.get());
            assertEquals(2, budget.reservation().used());
            assertEquals(50, budget.reservation().reservedMicros());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shapingBoundsHighRateSpeechAndDoesNotModifyItsInput() {
        byte[] source = new byte[48_000 * 12 * 2];
        java.util.Arrays.fill(source, (byte) 10);
        var original = new PcmAudio(48_000, source);
        var shaped = CatVoice.shape(original);
        assertEquals(16_000, shaped.sampleRate());
        assertEquals(CatVoice.MAX_BYTES, shaped.byteSize());
        assertArrayEquals(source, original.samples());
        assertEquals(0, shaped.samples()[0]);
        assertEquals(0, shaped.samples()[shaped.byteSize() - 1]);
    }
}
