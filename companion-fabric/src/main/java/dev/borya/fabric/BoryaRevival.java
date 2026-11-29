package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives;
import dev.borya.fabric.mixin.ServerWorldEntityStorage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Revival operations run on the logical server and never add chunk tickets. */
final class BoryaRevival {
    private static final Logger LOGGER = LoggerFactory.getLogger(BoryaRevival.class);
    private static final int TICK_INTERVAL = 20;
    private static final int BATCH_SIZE = 4;
    private static final String TAG_PREFIX = "boryansk.revival.";

    private BoryaRevival() {}

    record Site(RegistryKey<World> dimension, BlockPos position) {
        Site {
            Objects.requireNonNull(dimension, "dimension");
            position = position.toImmutable();
        }

        static Site in(ServerWorld world, BlockPos position) {
            return new Site(world.getRegistryKey(), position);
        }

        NbtCompound write() {
            var nbt = new NbtCompound();
            nbt.putString("dimension", dimension.getValue().toString());
            nbt.putLong("position", position.asLong());
            return nbt;
        }

        static Site read(NbtCompound nbt) {
            var id = Identifier.tryParse(nbt.getString("dimension"));
            if (!nbt.contains("dimension", NbtElement.STRING_TYPE) || id == null
                    || !nbt.contains("position", NbtElement.LONG_TYPE)) {
                throw new IllegalArgumentException("Invalid revival location");
            }
            return new Site(RegistryKey.of(RegistryKeys.WORLD, id), BlockPos.fromLong(nbt.getLong("position")));
        }
    }

    record Plan(UUID previousEntity, Optional<Site> death, Optional<Site> target) {
        Plan {
            Objects.requireNonNull(previousEntity, "previousEntity");
            Objects.requireNonNull(death, "death");
            Objects.requireNonNull(target, "target");
        }

        Plan at(Site fixedTarget) {
            return new Plan(previousEntity, death, Optional.of(fixedTarget));
        }

        UUID replacement(UUID companion) {
            String key = "boryansk:revival:" + companion + ':' + previousEntity;
            return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        }

        NbtCompound write() {
            var nbt = new NbtCompound();
            nbt.putUuid("previous", previousEntity);
            death.ifPresent(site -> nbt.put("death", site.write()));
            target.ifPresent(site -> nbt.put("target", site.write()));
            return nbt;
        }

        static Plan read(NbtCompound nbt) {
            if (!nbt.containsUuid("previous")) {
                throw new IllegalArgumentException("Missing physical UUID in revival plan");
            }
            return new Plan(nbt.getUuid("previous"), readSite(nbt, "death"), readSite(nbt, "target"));
        }

        private static Optional<Site> readSite(NbtCompound nbt, String key) {
            return nbt.contains(key) ? Optional.of(Site.read(BoryaWorldState.compound(nbt, key))) : Optional.empty();
        }
    }

    static void tick(MinecraftServer server) {
        var overworld = server.getOverworld();
        if (overworld == null || server.getTicks() % TICK_INTERVAL != 0 || BoryaFabric.originalType() == null) {
            return;
        }
        var state = BoryaWorldState.get(server).orElse(null);
        if (state == null) {
            return;
        }
        for (UUID id : state.nextAutomaticRevivalBatch(BATCH_SIZE)) {
            var companion = state.registry().find(id).orElseThrow();
            if (attempt(server, state, companion, CompanionLives.Trigger.AUTOMATIC)) {
                companion.skills().ownerId().map(server.getPlayerManager()::getPlayer).ifPresent(player ->
                        player.sendMessage(BoryaCommands.message("revived", "%s has revived.", companion.name()), false));
            }
        }
    }

    static boolean attempt(MinecraftServer server, BoryaWorldState state, Companion companion, CompanionLives.Trigger trigger) {
        long tick = server.getOverworld().getTime();
        if (!companion.lives().readyToRevive(trigger, tick)) {
            return false;
        }
        UUID oldEntity = companion.lives().deaths().getLast().entityId();
        var plan = state.revivalPlan(companion.id()).orElseGet(() -> new Plan(oldEntity, Optional.empty(), Optional.empty()));
        UUID replacement = plan.replacement(companion.id());
        if (state.isRemovedEntity(replacement)) {
            return false;
        }
        String tag = TAG_PREFIX + companion.id();
        Companion.Entity found = null;
        for (var world : server.getWorlds()) {
            var old = world.getEntity(oldEntity);
            if (old != null && old.isAlive()) {
                if (!BoryaFabric.isBorya(old) || state.registry().findByEntity(oldEntity).isPresent()) {
                    return false;
                }
                // A chunk saved before the recorded death can still contain the previous body.
                old.discard();
            }
            var existing = world.getEntity(replacement);
            if (existing != null) {
                if (found != null || !existing.isAlive() || !BoryaFabric.isBorya(existing)
                        || !existing.getCommandTags().contains(tag)) {
                    return false;
                }
                found = BoryaFabric.binding(existing, world);
            }
        }
        if (found != null) {
            if (!finish(state, companion.id(), found, trigger, tick)) {
                return false;
            }
            BoryaEmergencyStop.apply(BoryaFabric.loadedBorya(server, found), companion.routine().stopped());
            return true;
        }

        Optional<Site> target = plan.target().or(() -> findTarget(server, state, companion.id(), plan));
        if (target.isEmpty()) {
            return false;
        }
        var site = target.orElseThrow();
        var world = server.getWorld(site.dimension());
        var type = BoryaFabric.originalType();
        if (world == null || type == null || !safeColumn(world, site.position())) {
            return false;
        }
        var created = type.create(world, null, site.position(), SpawnReason.COMMAND, false, false);
        if (!(created instanceof LivingEntity entity) || !BoryaFabric.isBorya(entity) || !world.isSpaceEmpty(entity)) {
            return false;
        }
        if (plan.target().isEmpty()) {
            state.setRevivalPlan(companion.id(), plan.at(site));
        }
        if (!state.checkpoint(server)) {
            return false;
        }
        entity.setUuid(replacement);
        entity.addCommandTag(tag);
        entity.setCustomName(Text.literal(companion.name()));
        if (entity instanceof MobEntity mob) {
            mob.setPersistent();
        }
        BoryaEmergencyStop.apply(entity, companion.routine().stopped());
        if (!world.spawnEntity(entity)) {
            return false;
        }
        // The saved plan can adopt this UUID on restart once the entity reaches disk.
        try {
            ((ServerWorldEntityStorage) world).boryansk$entityManager().flush();
        } catch (RuntimeException error) {
            entity.discard();
            LOGGER.error("Could not save revived companion {}", companion.id(), error);
            return false;
        }
        if (!finish(state, companion.id(), BoryaFabric.binding(entity, world), trigger, tick)) {
            entity.discard();
            return false;
        }
        return true;
    }

    private static boolean finish(BoryaWorldState state, UUID companion, Companion.Entity replacement,
            CompanionLives.Trigger trigger, long tick) {
        if (!state.registry().recordRevival(companion, replacement, trigger, tick)) {
            return false;
        }
        state.clearRevivalPlan(companion);
        state.markDirty();
        return true;
    }

    private static Optional<Site> findTarget(MinecraftServer server, BoryaWorldState state, UUID companion, Plan plan) {
        var candidates = new ArrayList<Site>();
        state.home(companion).ifPresent(candidates::add);
        plan.death().ifPresent(candidates::add);
        var overworld = server.getOverworld();
        candidates.add(Site.in(overworld, overworld.getSpawnPos()));
        return firstSafeSite(server, candidates);
    }

    private static Optional<Site> firstSafeSite(MinecraftServer server, List<Site> candidates) {
        for (var anchor : candidates) {
            var world = server.getWorld(anchor.dimension());
            if (world == null) {
                continue;
            }
            for (var position : BlockPos.iterateOutwards(anchor.position(), 2, 2, 2)) {
                if (safeColumn(world, position)) {
                    return Optional.of(Site.in(world, position));
                }
            }
        }
        return Optional.empty();
    }

    static boolean safeColumn(ServerWorld world, BlockPos pos) {
        if (!world.isChunkLoaded(ChunkPos.toLong(pos)) || !world.shouldTickEntity(pos)
                || !world.isInBuildLimit(pos.down()) || !world.isInBuildLimit(pos.up())
                || !world.getWorldBorder().contains(pos)) {
            return false;
        }
        for (int x = (pos.getX() - 1) >> 4; x <= (pos.getX() + 1) >> 4; x++) {
            for (int z = (pos.getZ() - 1) >> 4; z <= (pos.getZ() + 1) >> 4; z++) {
                if (!world.getChunkManager().isChunkLoaded(x, z)) {
                    return false;
                }
            }
        }
        var floorPos = pos.down();
        var floor = world.getBlockState(floorPos);
        return !unsafeFloor(floor) && floor.isSideSolidFullSquare(world, floorPos, Direction.UP)
                && world.getBlockState(pos).isAir() && world.getBlockState(pos.up()).isAir();
    }

    static boolean unsafeFloor(BlockState state) {
        return !state.getFluidState().isEmpty() || state.isOf(Blocks.MAGMA_BLOCK) || state.isOf(Blocks.CACTUS)
                || state.isOf(Blocks.CAMPFIRE) || state.isOf(Blocks.SOUL_CAMPFIRE) || state.isOf(Blocks.POWDER_SNOW);
    }
}
