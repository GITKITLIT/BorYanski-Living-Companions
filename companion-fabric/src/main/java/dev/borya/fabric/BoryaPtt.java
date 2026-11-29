package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionRegistry.Selection;
import dev.borya.fabric.network.CompanionPttPackets.Finish;
import dev.borya.fabric.network.CompanionPttPackets.State;
import dev.borya.fabric.network.CompanionPttPackets.Target;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;

final class BoryaPtt {
    private static final long ATTEMPT_NANOS = Duration.ofSeconds(90).toNanos();
    private final Map<UUID, Attempt> attempts = new HashMap<>();

    void start(ServerPlayerEntity player, UUID request) {
        if (!ServerPlayNetworking.canSend(player, State.ID)) {
            return;
        }
        UUID actor = player.getUuid();
        attempts.remove(actor);
        var selection = selection(player).orElse(null);
        var companion = selection == null ? null : BoryaChat.ownedTarget(player, selection.companionId()).orElse(null);
        if (companion == null) {
            denied(player, request);
            return;
        }
        attempts.put(actor, new Attempt(request, selection, player.getServerWorld(), System.nanoTime()));
        String modId = BoryaWorldState.get(player.getServer())
                .map(state -> BoryaCompanionIds.requireModId(state.registry(), companion.id()))
                .orElse("");
        ServerPlayNetworking.send(player,
                new State(request, Optional.of(new Target(companion.id(), modId, companion.name()))));
    }

    Optional<Companion> finish(ServerPlayerEntity player, Finish packet) {
        var attempt = attempts.get(player.getUuid());
        if (attempt == null || !attempt.request().equals(packet.attempt())) {
            return Optional.empty();
        }
        attempts.remove(player.getUuid());
        if (packet.text().isBlank()) {
            return Optional.empty();
        }
        var target = current(player, attempt);
        if (target.isEmpty()) {
            player.sendMessage(Text.translatable("ptt.boryansk.cancelled"), true);
        }
        return target;
    }

    void tick(MinecraftServer server) {
        attempts.entrySet().removeIf(entry -> {
            var player = server.getPlayerManager().getPlayer(entry.getKey());
            if (player == null) {
                return true;
            }
            var attempt = entry.getValue();
            if (current(player, attempt).isPresent()) {
                return false;
            }
            denied(player, attempt.request());
            return true;
        });
    }

    void cancel(ServerPlayerEntity player, boolean notify) {
        var attempt = attempts.remove(player.getUuid());
        if (attempt != null && notify) {
            denied(player, attempt.request());
        }
    }

    private static Optional<Companion> current(ServerPlayerEntity player, Attempt attempt) {
        if (player.getServerWorld() != attempt.world() || System.nanoTime() - attempt.startedAt() >= ATTEMPT_NANOS
                || selection(player).filter(attempt.selection()::equals).isEmpty()) {
            return Optional.empty();
        }
        return BoryaChat.ownedTarget(player, attempt.selection().companionId());
    }

    private static Optional<Selection> selection(ServerPlayerEntity player) {
        return BoryaWorldState.get(player.getServer()).flatMap(state -> state.registry().selection(player.getUuid()));
    }

    private static void denied(ServerPlayerEntity player, UUID request) {
        if (ServerPlayNetworking.canSend(player, State.ID)) {
            ServerPlayNetworking.send(player, new State(request, Optional.empty()));
        }
    }

    private record Attempt(UUID request, Selection selection, ServerWorld world, long startedAt) {}
}
