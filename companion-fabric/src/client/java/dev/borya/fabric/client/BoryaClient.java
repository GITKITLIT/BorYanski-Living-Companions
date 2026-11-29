package dev.borya.fabric.client;

import dev.borya.companion.CompanionLives.Status;
import dev.borya.fabric.network.CompanionHudPackets.Update;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogReply;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

public final class BoryaClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        var openMenu = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.boryansk.skills", GLFW.GLFW_KEY_M, "key.categories.boryansk"));
        var openWheel = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.boryansk.wheel", GLFW.GLFW_KEY_G, "key.categories.boryansk"));
        var toggleHud = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.boryansk.hud", GLFW.GLFW_KEY_J, "key.categories.boryansk"));
        var centerSettings = new BoryaCenterSettings();
        var hudSettings = new BoryaHudSettings();
        var hud = new BoryaHudView(hudSettings);
        ClientPlayNetworking.registerGlobalReceiver(Update.ID, (update, context) -> hud.accept(update, context.client()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> hud.reset());
        HudRenderCallback.EVENT.register((context, tickCounter) -> hud.render(MinecraftClient.getInstance(), context));
        ClientPlayNetworking.registerGlobalReceiver(Reply.ID, (reply, context) -> {
            if (context.client().currentScreen instanceof BoryaSkillsScreen screen) {
                screen.accept(reply);
            } else if (context.client().currentScreen instanceof BoryaWheelScreen wheel) {
                wheel.accept(reply);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(PublicCatalogReply.ID, (reply, context) -> {
            if (context.client().currentScreen instanceof BoryaSkillsScreen screen) {
                screen.accept(reply);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            hud.tick(client);
            while (toggleHud.wasPressed()) {
                hud.toggle(client);
            }
            while (openWheel.wasPressed()) {
                if (client.player == null || client.currentScreen != null) {
                    continue;
                }
                if (ClientPlayNetworking.canSend(Request.ID)) {
                    client.setScreen(new BoryaWheelScreen(hudSettings, centerSettings, hud::interactedWith));
                } else {
                    client.player.sendMessage(Text.translatable("screen.boryansk.wheel.server_unavailable"), true);
                }
            }
            while (openMenu.wasPressed()) {
                if (client.player == null || client.currentScreen != null) {
                    continue;
                }
                if (ClientPlayNetworking.canSend(Request.ID)) {
                    client.setScreen(new BoryaSkillsScreen(hudSettings, centerSettings, hud::interactedWith));
                } else {
                    client.player.sendMessage(Text.translatable("screen.boryansk.skills.server_unavailable"), true);
                }
            }
        });
    }

    static Text lifeStatus(Status status) {
        return Text.translatable("command.boryansk.life_" + switch (status) {
            case ALIVE -> "alive";
            case REVIVING -> "pending";
            case WAITING_FOR_ITEM -> "waiting_item";
            case WAITING_FOR_ADMIN -> "waiting_admin";
            case ARCHIVED -> "archived";
        });
    }
}
