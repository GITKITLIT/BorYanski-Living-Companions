package dev.borya.fabric;

import dev.borya.companion.Companion;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;

final class BoryaEmergencyStop {
    private static final String MANAGED_NO_AI = "boryansk.stop_no_ai";

    private BoryaEmergencyStop() {}

    static boolean setStopped(MinecraftServer server, BoryaWorldState state, UUID actor, Companion companion,
            boolean stopped) {
        if (!state.registry().setEmergencyStop(actor, companion.id(), stopped)) {
            return false;
        }
        if (companion.routine().stopped() != stopped) {
            state.markDirty();
        }
        companion.entity().ifPresent(binding -> apply(BoryaFabric.loadedBorya(server, binding), stopped));
        return true;
    }

    static void apply(Entity entity, boolean stopped) {
        if (entity == null) {
            return;
        }
        if (entity instanceof MobEntity mob) {
            if (stopped) {
                mob.getNavigation().stop();
                mob.setTarget(null);
                // Only change NoAI if the entity can record that this mod changed it.
                if (!mob.isAiDisabled() && (mob.getCommandTags().contains(MANAGED_NO_AI) || mob.addCommandTag(MANAGED_NO_AI))) {
                    mob.setAiDisabled(true);
                }
            } else if (mob.removeCommandTag(MANAGED_NO_AI)) {
                mob.setAiDisabled(false);
            }
        }
        if (stopped) {
            entity.setVelocity(0.0, entity.getVelocity().getY(), 0.0);
        }
    }

    static boolean allowDamage(LivingEntity victim, DamageSource source, float amount) {
        if (!(victim.getWorld() instanceof ServerWorld world)) {
            return true;
        }
        var attacker = source.getAttacker();
        if (attacker == null || !BoryaFabric.isBorya(attacker)) {
            return true;
        }
        return BoryaWorldState.get(world.getServer())
                .map(state -> !state.registry().isEmergencyStopped(attacker.getUuid()))
                .orElseGet(() -> !attacker.getCommandTags().contains(MANAGED_NO_AI));
    }
}
