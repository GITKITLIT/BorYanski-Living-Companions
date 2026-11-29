package dev.borya.fabric.client;

import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;

final class BoryaPortrait {
    private BoryaPortrait() {}

    static LivingEntity resolve(MinecraftClient client, EntityReference reference) {
        if (reference == null || client.world == null) {
            return null;
        }
        var entity = client.world.getEntityById(reference.networkId());
        return entity instanceof LivingEntity living && living.isAlive() && reference.uuid().equals(living.getUuid())
                ? living : null;
    }
}
