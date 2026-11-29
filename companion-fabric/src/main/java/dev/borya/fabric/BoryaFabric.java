package dev.borya.fabric;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.mob.Monster;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

public final class BoryaFabric implements ModInitializer {
    private static final Identifier BORYA = Identifier.of("mcfriend", "borya");

    @Override
    public void onInitialize() {
        BoryaSkillMenu.register();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> BoryaCommands.register(dispatcher));
        ServerEntityEvents.ENTITY_LOAD.register(BoryaFabric::onEntityLoad);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> BoryaWorldState.get(server)
                .ifPresent(state -> discardRemoved(server, state.removedEntities())));
        ServerLivingEntityEvents.ALLOW_DAMAGE.register(BoryaEmergencyStop::allowDamage);
        ServerLivingEntityEvents.AFTER_DEATH.register(BoryaFabric::onDeath);
        ServerTickEvents.END_SERVER_TICK.register(BoryaRevival::tick);
        ServerTickEvents.END_SERVER_TICK.register(BoryaActivityExperience::tick);
        BoryaHud.register();
        BoryaChat.register();
    }

    static boolean isBorya(Entity entity) {
        return entity instanceof LivingEntity && BORYA.equals(Registries.ENTITY_TYPE.getId(entity.getType()));
    }

    public static boolean isRemovedCompanionEntity(Entity entity) {
        return entity.getWorld() instanceof ServerWorld world && isBorya(entity)
                && BoryaWorldState.get(world.getServer()).map(state -> state.isRemovedEntity(entity.getUuid())).orElse(false);
    }

    static void discardRemoved(MinecraftServer server, Set<UUID> ids) {
        for (var world : server.getWorlds()) {
            for (var id : ids) {
                var entity = world.getEntity(id);
                if (entity != null && isBorya(entity)) {
                    entity.discard();
                }
            }
        }
    }

    static EntityType<?> originalType() {
        return Registries.ENTITY_TYPE.containsId(BORYA) ? Registries.ENTITY_TYPE.get(BORYA) : null;
    }

    static Companion.Entity binding(Entity entity, ServerWorld world) {
        return new Companion.Entity(entity.getUuid(), world.getRegistryKey().getValue().toString());
    }

    static Entity loadedBorya(MinecraftServer server, Companion.Entity binding) {
        var dimension = Identifier.tryParse(binding.dimension());
        var world = dimension == null ? null : server.getWorld(RegistryKey.of(RegistryKeys.WORLD, dimension));
        var entity = world == null ? null : world.getEntity(binding.entityId());
        return entity != null && entity.isAlive() && isBorya(entity) ? entity : null;
    }

    static void syncName(Entity entity, String name) {
        var label = Text.literal(name);
        if (!label.equals(entity.getCustomName())) {
            entity.setCustomName(label);
        }
    }

    private static void onDeath(LivingEntity entity, DamageSource damage) {
        if (!(entity.getWorld() instanceof ServerWorld world)) {
            return;
        }
        if (isBorya(entity)) {
            recordBoryaDeath(entity, damage, world);
        } else if (entity instanceof Monster && damage.getAttacker() instanceof LivingEntity fighter
                && fighter.getWorld() == world && fighter.isAlive() && isBorya(fighter)) {
            BoryaWorldState.get(world.getServer()).ifPresent(state -> {
                if (state.registry().earnExperience(binding(fighter, world))) {
                    state.markDirty();
                }
            });
        }
    }

    private static void recordBoryaDeath(LivingEntity entity, DamageSource damage, ServerWorld world) {
        var state = BoryaWorldState.get(world.getServer()).orElse(null);
        if (state == null) {
            return;
        }
        var companion = state.registry().findByEntity(entity.getUuid()).orElse(null);
        if (companion == null) {
            return;
        }
        String cause = damage.getName();
        if (cause.isBlank() || cause.length() > 128) {
            cause = "unknown";
        }
        var previousDeaths = companion.lives().deaths();
        long tick = world.getServer().getOverworld().getTime();
        if (tick < 0 || (!previousDeaths.isEmpty() && tick < previousDeaths.getLast().worldTick())) {
            return;
        }
        if (state.registry().recordDeath(companion.id(), new CompanionLives.Death(entity.getUuid(), cause, tick))) {
            var updated = state.registry().find(companion.id()).orElseThrow();
            if (updated.lives().status() != CompanionLives.Status.ARCHIVED) {
                state.setRevivalPlan(companion.id(), new BoryaRevival.Plan(entity.getUuid(),
                        java.util.Optional.of(BoryaRevival.Site.in(world, entity.getBlockPos())), java.util.Optional.empty()));
            }
            state.markDirty();
        }
    }

    private static void onEntityLoad(Entity entity, ServerWorld world) {
        if (!isBorya(entity) || !entity.isAlive()) {
            return;
        }
        BoryaWorldState.get(world.getServer()).ifPresent(state -> state.registry().findByEntity(entity.getUuid())
                .ifPresent(companion -> {
                    syncName(entity, companion.name());
                    var current = binding(entity, world);
                    var previous = companion.entity().orElseThrow();
                    if (!current.equals(previous) && state.registry().bindEntity(companion.id(), current)) {
                        state.markDirty();
                    }
                    BoryaEmergencyStop.apply(entity, companion.routine().stopped());
                }));
    }
}
