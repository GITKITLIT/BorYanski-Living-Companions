package dev.borya.fabric;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * Issues single-use, time-limited, opaque non-UUID confirmation tokens bound to the authenticated player/session,
 * the specific operation, the target companion, and an expected state payload.
 */
final class BoryaCommandConfirmation {
    enum Operation {
        RELEASE,
        REMOVE,
        LEGACY_IMPORT,
        TRANSFER_ACCEPT,
        TRANSFER_DECLINE
    }

    static final long DEFAULT_VALID_TICKS = 600;
    private static final int TOKEN_LENGTH = 16;
    private static final int MAX_PENDING = 1_024;
    private static final int MAX_PENDING_PER_ACTOR = 64;
    private static final char[] ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final Object CONSOLE_SESSION = new Object();
    private static final UUID CONSOLE_ACTOR = new UUID(0, 0);

    private final SecureRandom random = new SecureRandom();
    private final Map<Slot, Pending> pending = new LinkedHashMap<>();

    synchronized String issue(ServerPlayerEntity player, Operation operation, UUID companionId, Object payload,
            long tick, long ttlTicks) {
        Objects.requireNonNull(player, "player");
        return issueInternal(player.getUuid(), player.networkHandler, operation, companionId, payload, tick, ttlTicks);
    }

    synchronized String issueForSource(ServerPlayerEntity player, Operation operation, UUID companionId, Object payload,
            long tick, long ttlTicks) {
        if (player != null) {
            return issueInternal(player.getUuid(), player.networkHandler, operation, companionId, payload, tick, ttlTicks);
        }
        return issueInternal(CONSOLE_ACTOR, CONSOLE_SESSION, operation, companionId, payload, tick, ttlTicks);
    }

    synchronized String issueForActor(UUID actorId, Object session, Operation operation, UUID companionId, Object payload,
            long tick, long ttlTicks) {
        return issueInternal(actorId, session, operation, companionId, payload, tick, ttlTicks);
    }

    synchronized <T> Optional<T> consume(ServerPlayerEntity player, Operation operation, UUID companionId, String token,
            long tick, Class<T> payloadType) {
        Objects.requireNonNull(player, "player");
        return consumeInternal(player.getUuid(), player.networkHandler, operation, companionId, token, tick, payloadType);
    }

    synchronized <T> Optional<T> consumeForActor(UUID actorId, Object session, Operation operation, UUID companionId,
            String token, long tick, Class<T> payloadType) {
        return consumeInternal(actorId, session, operation, companionId, token, tick, payloadType);
    }

    synchronized <T> Optional<T> consumeForSource(ServerPlayerEntity player, Operation operation, UUID companionId,
            String token, long tick, Class<T> payloadType) {
        if (player != null) {
            return consumeInternal(player.getUuid(), player.networkHandler, operation, companionId, token, tick,
                    payloadType);
        }
        return consumeInternal(CONSOLE_ACTOR, CONSOLE_SESSION, operation, companionId, token, tick, payloadType);
    }

    synchronized void invalidateCompanion(ServerPlayerEntity player, Operation operation, UUID companionId) {
        if (player == null || operation == null || companionId == null) {
            return;
        }
        pending.remove(new Slot(player.getUuid(), operation, companionId));
    }

    private String issueInternal(UUID actorId, Object session, Operation operation, UUID companionId, Object payload,
            long tick, long ttlTicks) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(companionId, "companionId");
        Objects.requireNonNull(payload, "payload");
        if (tick < 0 || ttlTicks <= 0) {
            throw new IllegalArgumentException("Invalid confirmation lifetime");
        }
        pruneExpired(tick);
        var key = slot(actorId, operation, companionId);
        pending.remove(key);
        enforceActorQuota(actorId);
        while (pending.size() >= MAX_PENDING) {
            Iterator<Slot> iterator = pending.keySet().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            iterator.next();
            iterator.remove();
        }
        long expiresAt = tick > Long.MAX_VALUE - ttlTicks ? Long.MAX_VALUE : tick + ttlTicks;
        String token = generateToken();
        pending.put(key, new Pending(token, session, companionId, payload, tick, expiresAt));
        return token;
    }

    private void enforceActorQuota(UUID actorId) {
        int count = 0;
        for (Slot slot : pending.keySet()) {
            if (slot.actorId().equals(actorId)) {
                count++;
            }
        }
        if (count < MAX_PENDING_PER_ACTOR) {
            return;
        }
        Iterator<Slot> iterator = pending.keySet().iterator();
        while (iterator.hasNext() && count >= MAX_PENDING_PER_ACTOR) {
            if (iterator.next().actorId().equals(actorId)) {
                iterator.remove();
                count--;
            }
        }
    }

    private <T> Optional<T> consumeInternal(UUID actorId, Object session, Operation operation, UUID companionId,
            String token, long tick, Class<T> payloadType) {
        if (token == null || token.isBlank() || companionId == null || operation == null || tick < 0) {
            return Optional.empty();
        }
        var key = slot(actorId, operation, companionId);
        var entry = pending.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.session() != session || tick < entry.issuedAt() || tick >= entry.expiresAt()) {
            pending.remove(key);
            return Optional.empty();
        }
        if (!entry.companionId().equals(companionId) || !constantTimeEquals(entry.token(), token)) {
            return Optional.empty();
        }
        pending.remove(key);
        if (!payloadType.isInstance(entry.payload())) {
            return Optional.empty();
        }
        return Optional.of(payloadType.cast(entry.payload()));
    }

    private static Slot slot(UUID actorId, Operation operation, UUID companionId) {
        return switch (operation) {
            // Single active confirmation per player+operation for destructive commands; per companion for transfers.
            case RELEASE, REMOVE, LEGACY_IMPORT -> new Slot(actorId, operation, null);
            case TRANSFER_ACCEPT, TRANSFER_DECLINE -> new Slot(actorId, operation, companionId);
        };
    }

    private void pruneExpired(long tick) {
        pending.values().removeIf(entry -> tick < entry.issuedAt() || tick >= entry.expiresAt());
    }

    private String generateToken() {
        var chars = new char[TOKEN_LENGTH];
        for (int index = 0; index < chars.length; index++) {
            chars[index] = ALPHABET[random.nextInt(ALPHABET.length)];
        }
        return new String(chars);
    }

    private static boolean constantTimeEquals(String expected, String supplied) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    private record Slot(UUID actorId, Operation operation, UUID companionScope) {}

    private record Pending(String token, Object session, UUID companionId, Object payload, long issuedAt, long expiresAt) {}
}
