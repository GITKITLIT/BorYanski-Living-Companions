package dev.borya.companion.voice;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;

public final class GroqSttProvider implements SttProvider {
    private final ProviderHttp http;
    private final URI endpoint;
    private final String key;
    private final String model;
    private final String language;
    private final Duration timeout;

    public GroqSttProvider(ProviderHttp http, URI endpoint, String key, String model, String language, Duration timeout) {
        this.http = http;
        this.endpoint = ProviderHttp.validateEndpoint(endpoint);
        if (!model.matches("[A-Za-z0-9_./:-]{1,128}") || !language.matches("[a-z]{2}|")
                || key.isBlank() || timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid STT configuration");
        }
        this.key = key;
        this.model = model;
        this.language = language;
        this.timeout = timeout;
    }

    @Override
    public String transcribe(byte[] pcm) throws IOException, InterruptedException {
        if (pcm.length < 2 || pcm.length > MAX_CLIP_BYTES || pcm.length % 2 != 0) {
            throw new IllegalArgumentException("Invalid PCM16 clip length");
        }
        String boundary = "borya-" + UUID.randomUUID();
        byte[] prefix = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        String languagePart = language.isEmpty() ? "" : field(boundary, "language", language);
        byte[] suffix = ("\r\n" + field(boundary, "model", model) + field(boundary, "response_format", "json")
                + languagePart + "--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] request = ByteBuffer.allocate(prefix.length + 44 + pcm.length + suffix.length).order(ByteOrder.LITTLE_ENDIAN)
                .put(prefix).put(ascii("RIFF")).putInt(pcm.length + 36).put(ascii("WAVEfmt "))
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                .putShort((short) 2).putShort((short) 16).put(ascii("data")).putInt(pcm.length).put(pcm).put(suffix).array();
        try {
            var response = http.postMultipart(endpoint, key, boundary, request, timeout, 8192);
            if (response.statusCode() != 200) {
                throw new ProviderHttp.StatusException(response.statusCode());
            }
            return decode(response.body());
        } finally {
            Arrays.fill(request, (byte) 0);
        }
    }

    private static String decode(byte[] body) throws IOException {
        try {
            var text = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject().get("text");
            if (text == null || !text.isJsonPrimitive() || !text.getAsJsonPrimitive().isString()) {
                throw new IOException("STT transcript missing");
            }
            String value = text.getAsString().strip();
            if (value.length() > MAX_TEXT_LENGTH || value.codePoints().anyMatch(Character::isISOControl)) {
                throw new IOException("STT transcript invalid");
            }
            return value;
        } catch (IllegalStateException | JsonParseException failure) {
            throw new IOException("STT response invalid");
        }
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }
}
