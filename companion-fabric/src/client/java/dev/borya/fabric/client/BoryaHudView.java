package dev.borya.fabric.client;

import dev.borya.companion.CompanionLives.Status;
import dev.borya.fabric.network.CompanionHudPackets.Card;
import dev.borya.fabric.network.CompanionHudPackets.Control;
import dev.borya.fabric.network.CompanionHudPackets.Update;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;

final class BoryaHudView {
    private UUID subscription;
    private Card card;

    void toggle(MinecraftClient client) {
        var player = client.player;
        if (player == null || client.currentScreen != null) {
            return;
        }
        if (!ClientPlayNetworking.canSend(Control.ID)) {
            reset();
            player.sendMessage(message("server_unavailable"), true);
            return;
        }
        boolean enabled = subscription == null;
        var id = enabled ? UUID.randomUUID() : subscription;
        card = null;
        subscription = enabled ? id : null;
        ClientPlayNetworking.send(new Control(id, enabled));
        player.sendMessage(message(enabled ? "enabled" : "disabled"), true);
    }

    void accept(Update update) {
        if (update.subscription().equals(subscription)) {
            card = update.card().orElse(null);
        }
    }

    void reset() {
        subscription = null;
        card = null;
    }

    void render(MinecraftClient client, DrawContext context) {
        var selected = card;
        if (selected == null || client.player == null || client.currentScreen != null || client.options.hudHidden) {
            return;
        }
        int width = Math.min(172, (context.getScaledWindowWidth() - 24) / 2);
        int height = context.getScaledWindowHeight();
        if (width < 100 || height < 135) {
            return;
        }
        int x = 8;
        int y = height / 3 + 12;
        int left = x + 7;
        int right = x + width - 6;
        int available = right - left;
        context.fill(x, y, x + width, y + 38, 0xDF1C1918);
        context.fill(x, y, x + 2, y + 38, 0xFF927250);

        var font = client.textRenderer;
        String uuid = selected.id().toString();
        String suffix = uuid.substring(uuid.length() - 8);
        int suffixWidth = font.getWidth(suffix);
        draw(context, font, selected.name(), left, y + 5, available - suffixWidth - 7, 0xFFEACB97);
        context.drawTextWithShadow(font, suffix, right - suffixWidth, y + 5, 0xFFC6BEB2);

        var status = selected.status() == Status.ALIVE && selected.stopped()
                ? message("stopped") : BoryaClient.lifeStatus(selected.status());
        draw(context, font, status.getString(), left, y + 16, available, 0xFFF2EDE5);
        String lives = selected.lives() < 0 ? "∞" : Integer.toString(selected.lives());
        var vitals = selected.healthPercent() >= 0 ? message("vitals", lives, selected.healthPercent())
                : message("lives", lives);
        draw(context, font, vitals.getString(), left, y + 27, available, 0xFFE5DCD0);
    }

    private static void draw(DrawContext context, TextRenderer font, String text, int x, int y, int width, int color) {
        if (font.getWidth(text) > width) {
            text = font.trimToWidth(text, Math.max(0, width - font.getWidth("…"))) + "…";
        }
        context.drawTextWithShadow(font, text, x, y, color);
    }

    private static Text message(String key, Object... args) {
        return Text.translatable("hud.boryansk." + key, args);
    }
}
