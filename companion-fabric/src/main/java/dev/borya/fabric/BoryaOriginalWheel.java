package dev.borya.fabric;

import dev.borya.companion.Companion;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;

/** Adapts the original wheel's target on the logical server. */
public final class BoryaOriginalWheel {
    private static final double ORIGINAL_RANGE_SQUARED = 128 * 128;
    private static final Map<ServerPlayNetworkHandler, UUID> OPEN_TARGETS = new WeakHashMap<>();

    private BoryaOriginalWheel() {}

    public static Entity resolve(ServerPlayerEntity player, Entity nearest) {
        var server = player.getServer();
        var state = BoryaWorldState.get(server).orElse(null);
        if (state == null) {
            return null;
        }
        var selected = state.registry().selected(player.getUuid()).orElse(null);
        if (selected != null) {
            return selectedBody(player, state);
        }
        // Keep the original interaction for entities outside the companion registry.
        return nearest != null && state.registry().findByEntity(nearest.getUuid()).isEmpty() ? nearest : null;
    }

    public static void opened(ServerPlayerEntity player) {
        var state = BoryaWorldState.get(player.getServer()).orElse(null);
        var body = state == null ? null : selectedBody(player, state);
        if (body == null) {
            OPEN_TARGETS.remove(player.networkHandler);
        } else {
            OPEN_TARGETS.put(player.networkHandler, body.getUuid());
        }
    }

    public static boolean canPick(ServerPlayerEntity player) {
        var state = BoryaWorldState.get(player.getServer()).orElse(null);
        if (state == null) {
            return false;
        }
        var shown = OPEN_TARGETS.remove(player.networkHandler);
        if (shown == null) {
            return state.registry().selected(player.getUuid()).isEmpty();
        }
        var body = selectedBody(player, state);
        return body != null && shown.equals(body.getUuid());
    }

    private static Entity selectedBody(ServerPlayerEntity player, BoryaWorldState state) {
        var registry = state.registry();
        var binding = registry.selected(player.getUuid())
                .flatMap(card -> BoryaSkillMenu.owned(registry, player.getUuid(), card.companionId()))
                .flatMap(Companion::entity).orElse(null);
        var body = binding == null ? null : BoryaFabric.loadedBorya(player.getServer(), binding);
        return body != null && body.getWorld() == player.getWorld()
                && body.squaredDistanceTo(player) <= ORIGINAL_RANGE_SQUARED ? body : null;
    }
}
