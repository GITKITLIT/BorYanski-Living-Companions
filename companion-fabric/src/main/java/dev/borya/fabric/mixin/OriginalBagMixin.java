package dev.borya.fabric.mixin;

import dev.borya.fabric.BoryaInventoryAccess;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.donila.friend.entity.BoryaBag", remap = false)
abstract class OriginalBagMixin {
    @Unique
    private Entity boryansk$body;

    @Inject(method = "<init>(ILnet/minecraft/class_1661;Lnet/donila/friend/entity/BoryaEntity;)V",
            at = @At("RETURN"), remap = false, require = 0)
    private void boryansk$rememberBody(int id, PlayerInventory inventory, @Coerce Object body, CallbackInfo callback) {
        boryansk$body = (Entity) body;
    }

    @Inject(method = "name=/^открыть$/", at = @At("HEAD"), cancellable = true, require = 0)
    private static void boryansk$protectOpen(PlayerEntity player, @Coerce Object body, CallbackInfo callback) {
        if (!BoryaInventoryAccess.permitted(player, (Entity) body, true)) {
            callback.cancel();
        }
    }

    @Inject(method = "method_7597", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void boryansk$protectSlots(PlayerEntity player, CallbackInfoReturnable<Boolean> callback) {
        callback.setReturnValue(BoryaInventoryAccess.permitted(player, boryansk$body, callback.getReturnValue()));
    }
}
