package dev.borya.fabric;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;

final class BoryaActivityExperience {
    private static final int SAMPLE_INTERVAL = 100;
    private static final int TICKS_PER_EXPERIENCE = 1_200;

    private Map<UUID, Activity> previous = Map.of();

    static void tick(MinecraftServer server) {
        if (server.getTicks() % SAMPLE_INTERVAL == 0) {
            BoryaWorldState.get(server).ifPresent(state -> state.activityExperience().sample(server, state));
        }
    }

    private void sample(MinecraftServer server, BoryaWorldState state) {
        var registry = state.registry();
        var bindings = registry.boundEntities();
        var observed = HashMap.<UUID, Activity>newHashMap(bindings.size());
        for (var binding : bindings) {
            var dimension = Identifier.tryParse(binding.dimension());
            var world = dimension == null ? null : server.getWorld(RegistryKey.of(RegistryKeys.WORLD, dimension));
            var entity = world == null ? null : world.getEntity(binding.entityId());
            if (entity == null || !entity.isAlive() || !BoryaFabric.isBorya(entity)) {
                continue;
            }
            var last = previous.get(binding.entityId());
            int activeTicks = last != null && last.entity() == entity ? last.advance(entity.age) : 0;
            if (activeTicks >= TICKS_PER_EXPERIENCE) {
                if (registry.earnExperience(binding)) {
                    state.markDirty();
                }
                activeTicks -= TICKS_PER_EXPERIENCE;
            }
            observed.put(binding.entityId(), new Activity(entity, entity.age, activeTicks));
        }
        previous = observed;
    }

    private record Activity(Entity entity, int age, int activeTicks) {
        int advance(int currentAge) {
            int elapsed = currentAge - age;
            return elapsed >= 0 && elapsed <= SAMPLE_INTERVAL ? activeTicks + elapsed : 0;
        }
    }
}
