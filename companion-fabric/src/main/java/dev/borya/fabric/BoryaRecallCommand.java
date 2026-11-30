package dev.borya.fabric;

import static dev.borya.fabric.BoryaCommands.fail;
import static dev.borya.fabric.BoryaCommands.resolveOwned;
import static dev.borya.fabric.BoryaCommands.state;
import static dev.borya.fabric.BoryaCommands.tell;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.borya.companion.Companion;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.entity.Entity;
import net.minecraft.entity.Leashable;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.TeleportTarget;

final class BoryaRecallCommand {
    private static final int SEARCH_RADIUS = 2;
    private static final int ATTEMPT_INTERVAL = 20;
    private static final Map<ServerPlayNetworkHandler, Integer> LAST_ATTEMPT = new WeakHashMap<>();

    enum Outcome { RECALLED, PLAYER_UNAVAILABLE, UNAVAILABLE, ATTACHED, THROTTLED, NO_SITE, FAILED }

    private BoryaRecallCommand() {}

    static LiteralArgumentBuilder<ServerCommandSource> command() {
        return literal("recall").then(argument("companion", StringArgumentType.greedyString())
                .suggests(BoryaCompanionIds::suggestOwned).executes(BoryaRecallCommand::recall));
    }

    private static int recall(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrThrow();
        var state = state(source);
        var companion = resolveOwned(state, player.getUuid(), StringArgumentType.getString(context, "companion"));
        String modId = BoryaCompanionIds.requireModId(state.registry(), companion.id());
        return switch (recall(state, player, companion)) {
            case RECALLED -> tell(source, "recalled", "Recalled %1$s · %2$s.", companion.name(), modId);
            case PLAYER_UNAVAILABLE -> fail(source, "recall_player_unavailable",
                    "You must be alive and outside spectator mode to recall Borya.");
            case UNAVAILABLE -> fail(source, "recall_unavailable", "Borya must be alive and loaded before you can recall them.");
            case ATTACHED -> fail(source, "recall_attached", "Dismount and remove any riders or leash before recalling Borya.");
            case THROTTLED -> fail(source, "recall_throttled", "Wait a moment before recalling a companion again.");
            case NO_SITE -> fail(source, "recall_no_site", "There is no safe loaded spot near you for Borya.");
            case FAILED -> fail(source, "recall_failed", "The server could not move this companion.");
        };
    }

    static Outcome recall(BoryaWorldState state, ServerPlayerEntity player, Companion companion) {
        if (!player.isAlive() || player.isSpectator()) {
            return Outcome.PLAYER_UNAVAILABLE;
        }
        var world = player.getServerWorld();
        var server = world.getServer();
        var binding = companion.entity().orElse(null);
        var entity = binding == null ? null : BoryaFabric.loadedBorya(server, binding);
        if (entity == null) {
            return Outcome.UNAVAILABLE;
        }
        if (entity.hasVehicle() || entity.hasPassengers() || (entity instanceof Leashable leash && leash.getLeashData() != null)) {
            return Outcome.ATTACHED;
        }
        if (entity.getWorld() != world && world.getEntity(entity.getUuid()) != null) {
            return Outcome.FAILED;
        }
        if (!startAttempt(player.networkHandler, server.getTicks())) {
            return Outcome.THROTTLED;
        }
        var arrival = findArrival(player, entity);
        if (arrival == null) {
            return Outcome.NO_SITE;
        }
        var moved = entity.teleportTo(new TeleportTarget(world, arrival, Vec3d.ZERO, entity.getYaw(), entity.getPitch(),
                TeleportTarget.NO_OP));
        if (moved == null || moved.getWorld() != world || !moved.getUuid().equals(binding.entityId())) {
            return Outcome.FAILED;
        }
        var updated = BoryaFabric.binding(moved, world);
        if (!binding.equals(updated)) {
            if (!state.registry().bindEntity(companion.id(), updated)) {
                return Outcome.FAILED;
            }
            state.markDirty();
        }
        moved.fallDistance = 0.0F;
        if (moved instanceof MobEntity mob) {
            mob.getNavigation().stop();
        }
        return Outcome.RECALLED;
    }

    private static synchronized boolean startAttempt(ServerPlayNetworkHandler connection, int tick) {
        var previous = LAST_ATTEMPT.get(connection);
        if (previous != null && Integer.compareUnsigned(tick - previous, ATTEMPT_INTERVAL) < 0) {
            return false;
        }
        LAST_ATTEMPT.put(connection, tick);
        return true;
    }

    private static Vec3d findArrival(ServerPlayerEntity player, Entity entity) {
        var world = player.getServerWorld();
        var playerBounds = player.getBoundingBox();
        var localBounds = entity.getBoundingBox().offset(-entity.getX(), -entity.getY(), -entity.getZ());
        for (var feet : BlockPos.iterateOutwards(player.getBlockPos(), SEARCH_RADIUS, SEARCH_RADIUS, SEARCH_RADIUS)) {
            if (!BoryaRevival.safeColumn(world, feet)) {
                continue;
            }
            var point = Vec3d.ofBottomCenter(feet);
            var bounds = localBounds.offset(point);
            if (!bounds.intersects(playerBounds) && clearArrival(world, entity, bounds, feet.getY())) {
                return point;
            }
        }
        return null;
    }

    private static boolean clearArrival(ServerWorld world, Entity entity, Box bounds, int feetY) {
        var border = world.getWorldBorder();
        var min = BlockPos.ofFloored(bounds.minX, bounds.minY, bounds.minZ);
        var max = BlockPos.ofFloored(Math.nextDown(bounds.maxX), Math.nextDown(bounds.maxY), Math.nextDown(bounds.maxZ));
        if (!world.isInBuildLimit(min) || !world.isInBuildLimit(max)
                || bounds.minX < border.getBoundWest() || bounds.maxX > border.getBoundEast()
                || bounds.minZ < border.getBoundNorth() || bounds.maxZ > border.getBoundSouth()) {
            return false;
        }
        // Collision shapes can extend one block outside the occupied cells.
        for (int x = (min.getX() - 1) >> 4; x <= (max.getX() + 1) >> 4; x++) {
            for (int z = (min.getZ() - 1) >> 4; z <= (max.getZ() + 1) >> 4; z++) {
                if (!world.getChunkManager().isChunkLoaded(x, z)) {
                    return false;
                }
            }
        }
        if (!world.isSpaceEmpty(entity, bounds)) {
            return false;
        }
        for (var pos : BlockPos.iterate(min, max)) {
            if (!world.getBlockState(pos).isAir()
                    || (pos.getY() == feetY && BoryaRevival.unsafeFloor(world.getBlockState(pos.down())))) {
                return false;
            }
        }
        return true;
    }
}
