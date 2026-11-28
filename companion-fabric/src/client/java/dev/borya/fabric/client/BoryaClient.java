package dev.borya.fabric.client;

import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

public final class BoryaClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        var openMenu = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.boryansk.skills", GLFW.GLFW_KEY_B, "key.categories.boryansk"));
        ClientPlayNetworking.registerGlobalReceiver(Reply.ID, (reply, context) -> {
            if (context.client().currentScreen instanceof BoryaSkillsScreen screen) {
                screen.accept(reply);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openMenu.wasPressed()) {
                if (client.player == null || client.currentScreen != null) {
                    continue;
                }
                if (ClientPlayNetworking.canSend(Request.ID)) {
                    client.setScreen(new BoryaSkillsScreen());
                } else {
                    client.player.sendMessage(Text.translatable("screen.boryansk.skills.server_unavailable"), true);
                }
            }
        });
    }
}
