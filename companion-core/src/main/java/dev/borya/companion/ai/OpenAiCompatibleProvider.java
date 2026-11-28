package dev.borya.companion.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.borya.companion.net.ProviderHttp;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

public final class OpenAiCompatibleProvider implements AiProvider {
    public enum TokenLimit {
        COMPLETION_TOKENS("max_completion_tokens"), LEGACY_TOKENS("max_tokens");

        private final String field;

        TokenLimit(String field) {
            this.field = field;
        }
    }

    private final ProviderHttp http;
    private final String id;
    private final URI endpoint;
    private final String model;
    private final Supplier<Optional<String>> credential;
    private final Duration timeout;
    private final TokenLimit tokenLimit;

    /** The endpoint is the configured chat/completions URL. The credential source belongs to the server. */
    public OpenAiCompatibleProvider(ProviderHttp http, String id, URI endpoint, String model,
            Supplier<Optional<String>> credential, Duration timeout, TokenLimit tokenLimit) {
        if (!id.matches("[a-z0-9_-]{1,48}") || model.isBlank() || model.length() > 128
                || timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid AI connection settings");
        }
        this.http = Objects.requireNonNull(http, "http");
        this.id = id;
        this.endpoint = ProviderHttp.validateEndpoint(endpoint);
        this.model = model;
        this.credential = Objects.requireNonNull(credential, "credential");
        this.timeout = timeout;
        this.tokenLimit = Objects.requireNonNull(tokenLimit, "tokenLimit");
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Scope scope() {
        return ProviderHttp.isLoopback(endpoint) ? Scope.LOCAL : Scope.CLOUD;
    }

    @Override
    public Reply complete(Request request) throws Failure, InterruptedException {
        var key = credential.get();
        if (scope() == Scope.CLOUD && key.isEmpty()) {
            throw new Failure(Issue.AUTHORIZATION);
        }
        var body = encode(request).getBytes(StandardCharsets.UTF_8);
        try {
            var response = http.post(endpoint, key, body, timeout, 131_072);
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new Failure(classifyStatus(status));
            }
            return decode(new String(response.body(), StandardCharsets.UTF_8));
        } catch (HttpTimeoutException error) {
            throw new Failure(Issue.TIMEOUT);
        } catch (ProviderHttp.ResponseTooLarge error) {
            throw new Failure(Issue.INVALID_RESPONSE);
        } catch (IOException error) {
            throw new Failure(Issue.UNAVAILABLE);
        } catch (IllegalArgumentException error) {
            throw new Failure(Issue.INVALID_REQUEST);
        }
    }

    private String encode(Request request) {
        var messages = new JsonArray();
        String language = request.language() == Language.RU ? "Russian" : "English";
        messages.add(message("system", "Reply in " + language + ".\n" + request.instruction()));
        for (var entry : request.messages()) {
            messages.add(message(entry.role() == Role.USER ? "user" : "assistant", entry.text()));
        }
        var payload = new JsonObject();
        payload.addProperty("model", model);
        payload.addProperty("stream", false);
        payload.addProperty(tokenLimit.field, request.maxOutputTokens());
        payload.add("messages", messages);
        return payload.toString();
    }

    private static JsonObject message(String role, String content) {
        var message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    private static Reply decode(String payload) throws Failure {
        try {
            var response = JsonParser.parseString(payload).getAsJsonObject();
            var content = response.getAsJsonArray("choices").get(0).getAsJsonObject()
                    .getAsJsonObject("message").get("content");
            if (content == null || !content.isJsonPrimitive() || !content.getAsJsonPrimitive().isString()) {
                throw new Failure(Issue.INVALID_RESPONSE);
            }
            return new Reply(content.getAsString(), readUsage(response));
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | ClassCastException
                | IndexOutOfBoundsException | NullPointerException error) {
            throw new Failure(Issue.INVALID_RESPONSE);
        }
    }

    private static Optional<Usage> readUsage(JsonObject response) {
        var field = response.get("usage");
        if (field == null || !field.isJsonObject()) {
            return Optional.empty();
        }
        try {
            var usage = field.getAsJsonObject();
            var input = usage.get("prompt_tokens");
            var output = usage.get("completion_tokens");
            if (input == null || output == null || !input.isJsonPrimitive() || !output.isJsonPrimitive()
                    || !input.getAsJsonPrimitive().isNumber() || !output.getAsJsonPrimitive().isNumber()) {
                return Optional.empty();
            }
            return Optional.of(new Usage(input.getAsBigDecimal().longValueExact(), output.getAsBigDecimal().longValueExact()));
        } catch (IllegalArgumentException | ArithmeticException error) {
            return Optional.empty();
        }
    }

    private static Issue classifyStatus(int status) {
        return switch (status) {
            case 401, 403 -> Issue.AUTHORIZATION;
            case 404, 405 -> Issue.MODEL_OR_ENDPOINT;
            case 408, 504 -> Issue.TIMEOUT;
            case 429 -> Issue.RATE_LIMITED;
            default -> status >= 500 ? Issue.UNAVAILABLE : Issue.INVALID_REQUEST;
        };
    }
}
