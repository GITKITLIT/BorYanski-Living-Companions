package dev.borya.fabric;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BoryaInventoryAccess {
    private static final double RANGE_SQUARED = 64;
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaInventoryAccess.class);

    private BoryaInventoryAccess() {}

    public static boolean permitted(PlayerEntity player, Entity body, boolean originalPermission) {
        if (!(player instanceof ServerPlayerEntity serverPlayer) || body == null) {
            return originalPermission;
        }
        return BoryaWorldState.get(serverPlayer.getServer()).map(state ->
                state.registry().findByEntity(body.getUuid()).map(companion ->
                        companion.skills().ownerId().filter(player.getUuid()::equals).isPresent()
                                && withinReach(serverPlayer, body)).orElse(originalPermission)).orElse(false);
    }

    static boolean withinReach(ServerPlayerEntity player, Entity body) {
        return player.isAlive() && !player.isSpectator() && body.isAlive() && player.getWorld() == body.getWorld()
                && player.squaredDistanceTo(body) <= RANGE_SQUARED;
    }

    static boolean open(ServerPlayerEntity player, Entity body) {
        try {
            Class<?> bag = Class.forName("net.donila.friend.entity.BoryaBag");
            var previous = player.currentScreenHandler;
            bag.getMethod("открыть", PlayerEntity.class, body.getClass()).invoke(null, player, body);
            return player.currentScreenHandler != previous;
        } catch (ReflectiveOperationException | LinkageError error) {
            LOGGER.warn("Could not open the original companion bag", error);
            return false;
        }
    }
}
