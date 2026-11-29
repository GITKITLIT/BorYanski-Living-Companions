package dev.borya.fabric.mixin;

import dev.borya.fabric.BoryaOriginalWheel;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.donila.friend.wheel.Wheel", remap = false)
abstract class OriginalWheelMixin {
    @Inject(method = "name=/^ближний$/", at = @At("RETURN"), cancellable = true, require = 0)
    private static void boryansk$resolveSelected(ServerPlayerEntity player, CallbackInfoReturnable<Entity> callback) {
        callback.setReturnValue(BoryaOriginalWheel.resolve(player, callback.getReturnValue()));
    }

    @Inject(method = "name=/^открыть$/", at = @At("HEAD"), require = 0)
    private static void boryansk$recordTarget(ServerPlayerEntity player, @Coerce Object request, CallbackInfo callback) {
        BoryaOriginalWheel.opened(player);
    }

    @Inject(method = "name=/^выбрал$/", at = @At("HEAD"), cancellable = true, require = 0)
    private static void boryansk$checkTarget(ServerPlayerEntity player, @Coerce Object choice,
            CallbackInfoReturnable<Boolean> callback) {
        if (!BoryaOriginalWheel.canPick(player)) {
            callback.setReturnValue(false);
        }
    }
}
