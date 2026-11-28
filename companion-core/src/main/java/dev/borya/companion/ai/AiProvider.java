package dev.borya.companion.ai;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface AiProvider {
    String id();

    Scope scope();

    Reply complete(Request request) throws Failure, InterruptedException;

    enum Scope { LOCAL, CLOUD }
    enum Language { RU, EN }
    enum Role { USER, ASSISTANT }

    record Message(Role role, String text) {
        public Message {
            Objects.requireNonNull(role, "role");
            if (text.isBlank() || text.length() > 4_096) {
                throw new IllegalArgumentException("Invalid chat message length");
            }
        }
    }

    /** instruction is supplied by the server. Player content belongs in messages. */
    record Request(Language language, String instruction, List<Message> messages, int maxOutputTokens) {
        public Request {
            Objects.requireNonNull(language, "language");
            messages = List.copyOf(messages);
            if (instruction.length() > 4_096 || messages.isEmpty() || messages.size() > 24
                    || messages.getLast().role() != Role.USER || maxOutputTokens < 1 || maxOutputTokens > 512
                    || messages.stream().mapToInt(message -> message.text().length()).sum() > 16_384) {
                throw new IllegalArgumentException("AI request exceeds its bounds or lacks a player message");
            }
        }
    }

    record Usage(long inputTokens, long outputTokens) {
        public Usage {
            if (inputTokens < 0 || outputTokens < 0) {
                throw new IllegalArgumentException("Token counts must be non-negative");
            }
        }
    }

    record Reply(String text, Optional<Usage> usage) {
        public Reply {
            Objects.requireNonNull(usage, "usage");
            if (text.isBlank() || text.length() > 8_192) {
                throw new IllegalArgumentException("Invalid AI reply length");
            }
        }
    }

    enum Issue {
        AUTHORIZATION, MODEL_OR_ENDPOINT, INVALID_REQUEST, INVALID_RESPONSE, TIMEOUT, UNAVAILABLE,
        RATE_LIMITED, BUSY, CIRCUIT_OPEN, CLOUD_CONSENT_REQUIRED, UNKNOWN_PROFILE;

        boolean retryable() {
            return this == TIMEOUT || this == UNAVAILABLE || this == RATE_LIMITED;
        }
    }

    final class Failure extends Exception {
        private final Issue issue;

        public Failure(Issue issue) {
            super(issue.name());
            this.issue = issue;
        }

        public Issue issue() {
            return issue;
        }
    }
}
