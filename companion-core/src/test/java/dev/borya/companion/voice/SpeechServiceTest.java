package dev.borya.companion.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.AiProvider.Scope;
import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class SpeechServiceTest {
    @Test
    void piperUsesLoopbackAndDecodesBoundedMonoPcm() throws Exception {
        var requestBody = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/synthesize", exchange -> {
            try {
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] wave = wave();
                exchange.sendResponseHeaders(200, wave.length);
                exchange.getResponseBody().write(wave);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try (var transport = new ProviderHttp()) {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/synthesize");
            var piper = new PiperTtsProvider(transport, "piper", endpoint);
            var voice = new TtsProvider.Voice("piper", "test_ru", Language.RU, OptionalInt.of(1), 2);
            var clip = piper.synthesize(voice, "Привет");
            assertEquals(16_000, clip.sampleRate());
            assertArrayEquals(new byte[]{1, 0, 2, 0}, clip.samples());
            assertTrue(requestBody.get().contains("\"length_scale\":0.5"));
            assertTrue(requestBody.get().contains("\"speaker_id\":1"));
            assertThrows(IllegalArgumentException.class,
                    () -> PcmAudio.decodeWave(Arrays.copyOf(wave(), 47)));
            assertThrows(IllegalArgumentException.class,
                    () -> new PiperTtsProvider(transport, "piper", URI.create("https://example.com/synthesize")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void speechFallbackKeepsIdentityAndPrivateAudioOutOfSharedCache() throws Exception {
        var attempts = new AtomicInteger();
        var failing = new StubVoice("bad", Scope.LOCAL, () -> { throw new IOException("fixture failure"); });
        var working = new StubVoice("local", Scope.LOCAL, () -> {
            attempts.incrementAndGet();
            return PcmAudio.decodeWave(wave());
        });
        var cloud = new StubVoice("cloud", Scope.CLOUD, () -> {
            throw new AssertionError("Cloud speech request was not allowed");
        });
        var settings = new SpeechService.Settings(List.of(voice("cloud"), voice("bad"), voice("local")), 0.7, 16);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID listener = UUID.randomUUID();
        try (var speech = new SpeechService(1, 4, List.of(failing, working, cloud))) {
            var rendered = speech.render(first, Optional.of(listener), Language.RU, "Привет", settings, false, false)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(first, rendered.companionId());
            assertEquals(Optional.of(listener), rendered.privateListener());
            assertTrue(rendered.audio().isPresent());
            assertTrue(speech.render(second, Optional.empty(), Language.RU, "Привет", settings, false, false)
                    .get(5, TimeUnit.SECONDS).audio().isPresent());
            assertTrue(speech.render(first, Optional.empty(), Language.RU, "Привет", settings, false, false)
                    .get(5, TimeUnit.SECONDS).audio().isPresent());
            assertEquals(2, attempts.get());
            var muted = speech.render(second, Optional.empty(), Language.RU, "Привет", settings, true, false)
                    .get(5, TimeUnit.SECONDS);
            assertEquals("Привет", muted.caption());
            assertTrue(muted.audio().isEmpty());
        }
    }

    private static TtsProvider.Voice voice(String id) {
        return new TtsProvider.Voice(id, "test_ru", Language.RU, OptionalInt.empty(), 1);
    }

    private static byte[] wave() {
        return ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(40)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(4).putShort((short) 1).putShort((short) 2).array();
    }

    private record StubVoice(String id, Scope scope, Synthesizer synthesizer) implements TtsProvider {
        @Override
        public PcmAudio synthesize(Voice voice, String text) throws IOException {
            return synthesizer.synthesize();
        }
    }

    @FunctionalInterface
    private interface Synthesizer {
        PcmAudio synthesize() throws IOException;
    }
}
