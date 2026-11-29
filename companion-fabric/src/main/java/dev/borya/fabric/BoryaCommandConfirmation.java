package dev.borya.fabric;

import dev.borya.companion.CompanionSkillState;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.network.ServerPlayNetworkHandler;

final class BoryaCommandConfirmation {
    private static final long VALID_TICKS = 600;
    private final Map<ServerPlayNetworkHandler, Pending> pending = new WeakHashMap<>();

    UUID issue(ServerPlayNetworkHandler connection, CompanionSkillState skills, long tick) {
        var request = new Pending(UUID.randomUUID(), skills, tick);
        pending.put(connection, request);
        return request.id();
    }

    Optional<CompanionSkillState> consume(ServerPlayNetworkHandler connection, UUID target, UUID id, long tick) {
        var request = pending.get(connection);
        if (request == null || !request.id().equals(id) || !request.skills().companionId().equals(target)) {
            return Optional.empty();
        }
        pending.remove(connection);
        return request.issuedAt() >= 0 && tick >= request.issuedAt() && tick - request.issuedAt() < VALID_TICKS
                ? Optional.of(request.skills()) : Optional.empty();
    }

    private record Pending(UUID id, CompanionSkillState skills, long issuedAt) {}
}
