package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionHudPackets.Card;
import dev.borya.fabric.network.CompanionHudPackets.Control;
import dev.borya.fabric.network.CompanionHudPackets.Update;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.ToIntFunction;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayNetworkHandler;

final class BoryaHud {
    private static final int UPDATE_INTERVAL = 10;

    private BoryaHud() {}

    static void register() {
        PayloadTypeRegistry.playC2S().register(Control.ID, Control.CODEC);
        PayloadTypeRegistry.playS2C().register(Update.ID, Update.CODEC);

        var viewers = new HashMap<ServerPlayNetworkHandler, Subscription>();
        ServerPlayNetworking.registerGlobalReceiver(Control.ID, (control, context) -> {
            var connection = context.player().networkHandler;
            var previous = viewers.get(connection);
            if (control.enabled()) {
                if (ServerPlayNetworking.canSend(connection, Update.ID)
                        && (previous == null || !previous.id().equals(control.subscription()))) {
                    viewers.put(connection, new Subscription(control.subscription(), null));
                }
            } else if (previous != null && previous.id().equals(control.subscription())) {
                viewers.remove(connection);
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((connection, server) -> viewers.remove(connection));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> viewers.keySet().removeIf(connection ->
                connection.player.getServerWorld().getServer() == server));
        ServerTickEvents.END_SERVER_TICK.register(server -> update(server, viewers));
    }

    private static void update(MinecraftServer server, Map<ServerPlayNetworkHandler, Subscription> viewers) {
        if (viewers.isEmpty() || server.getTicks() % UPDATE_INTERVAL != 0) {
            return;
        }
        var state = BoryaWorldState.get(server).orElse(null);
        for (var entry : viewers.entrySet()) {
            var connection = entry.getKey();
            var player = connection.player;
            if (player.getServerWorld().getServer() != server || !ServerPlayNetworking.canSend(connection, Update.ID)) {
                continue;
            }
            var subscription = entry.getValue();
            var card = state == null ? Optional.<Card>empty() : snapshot(state.registry(), player.getUuid(),
                    binding -> loadedHealth(server, binding));
            var update = new Update(subscription.id(), card);
            if (!update.equals(subscription.sent())) {
                ServerPlayNetworking.send(player, update);
                entry.setValue(new Subscription(subscription.id(), update));
            }
        }
    }

    static Optional<Card> snapshot(CompanionRegistry registry, UUID actor, ToIntFunction<Companion.Entity> health) {
        return registry.selected(actor).flatMap(selected -> BoryaSkillMenu.owned(registry, actor, selected.companionId()))
                .map(companion -> {
                    var lives = companion.lives();
                    int healthPercent = -1;
                    if (lives.status() == Status.ALIVE && companion.entity().isPresent()) {
                        healthPercent = health.applyAsInt(companion.entity().orElseThrow());
                    }
                    return new Card(companion.id(), BoryaCompanionIds.requireModId(registry, companion.id()),
                            companion.name(), lives.status(), lives.displayedLives().orElse(-1),
                            companion.routine().stopped(), healthPercent);
                });
    }

    private static int loadedHealth(MinecraftServer server, Companion.Entity binding) {
        return BoryaFabric.loadedBorya(server, binding) instanceof LivingEntity living
                ? healthPercent(living.getHealth(), living.getMaxHealth()) : -1;
    }

    static int healthPercent(float health, float maxHealth) {
        if (!Float.isFinite(health) || !Float.isFinite(maxHealth) || health <= 0 || maxHealth <= 0) {
            return -1;
        }
        return Math.min(100, Math.max(1, Math.round(100 * (health / maxHealth))));
    }

    private record Subscription(UUID id, Update sent) {}
}
