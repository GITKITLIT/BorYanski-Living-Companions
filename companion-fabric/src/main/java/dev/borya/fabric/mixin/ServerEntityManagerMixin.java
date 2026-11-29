package dev.borya.fabric.mixin;

import dev.borya.fabric.BoryaFabric;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerEntityManager;
import net.minecraft.world.entity.EntityLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerEntityManager.class)
abstract class ServerEntityManagerMixin {
    @Inject(method = "addEntity(Lnet/minecraft/world/entity/EntityLike;Z)Z", at = @At("HEAD"), cancellable = true)
    private void boryansk$rejectRemovedCompanion(EntityLike entity, boolean existing, CallbackInfoReturnable<Boolean> callback) {
        if (entity instanceof Entity body && BoryaFabric.isRemovedCompanionEntity(body)) {
            body.discard();
            callback.setReturnValue(false);
        }
    }
}
