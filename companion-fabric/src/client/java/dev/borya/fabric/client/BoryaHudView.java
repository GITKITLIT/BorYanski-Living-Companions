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
    private static final int MARGIN = 8;
    private static final int CARD_HEIGHT = 38;
    private static final int BOTTOM_RESERVED = 78;
    private final BoryaHudSettings settings;
    private UUID subscription;
    private Card card;

    BoryaHudView(BoryaHudSettings settings) {
        this.settings = settings;
    }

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
        int screenWidth = context.getScaledWindowWidth();
        int screenHeight = context.getScaledWindowHeight();
        if (screenWidth < 224 || screenHeight < 135) {
            return;
        }
        var layout = settings.current();
        float scale = Math.min(layout.scale().percent / 100f, (screenWidth - 24) / 200f);
        int width = Math.min(172, Math.max(100, (int) ((screenWidth - 24) / (2 * scale))));
        int drawnWidth = (int) Math.ceil(width * scale);
        int drawnHeight = (int) Math.ceil(CARD_HEIGHT * scale);
        int x = switch (layout.position()) {
            case TOP_RIGHT, BOTTOM_RIGHT -> screenWidth - drawnWidth - MARGIN;
            default -> MARGIN;
        };
        int y = switch (layout.position()) {
            case LEFT -> screenHeight / 3 + 12;
            case TOP_LEFT, TOP_RIGHT -> MARGIN;
            case BOTTOM_LEFT, BOTTOM_RIGHT -> Math.max(MARGIN, screenHeight - drawnHeight - BOTTOM_RESERVED);
        };
        var matrices = context.getMatrices();
        matrices.push();
        try {
            matrices.translate(x, y, 0);
            matrices.scale(scale, scale, 1);
            renderCard(context, client.textRenderer, selected, width, layout.background().color);
        } finally {
            matrices.pop();
        }
    }

    private static void renderCard(DrawContext context, TextRenderer font, Card selected, int width, int background) {
        int left = 7;
        int right = width - 6;
        int available = right - left;

        if (background != 0) {
            context.fill(0, 0, width, CARD_HEIGHT, background);
        }
        context.fill(0, 0, 2, CARD_HEIGHT, 0xFF927250);
        String uuid = selected.id().toString();
        String suffix = uuid.substring(uuid.length() - 8);
        int suffixWidth = font.getWidth(suffix);
        draw(context, font, selected.name(), left, 5, available - suffixWidth - 7, 0xFFEACB97);
        context.drawTextWithShadow(font, suffix, right - suffixWidth, 5, 0xFFC6BEB2);

        var status = selected.status() == Status.ALIVE && selected.stopped()
                ? message("stopped") : BoryaClient.lifeStatus(selected.status());
        draw(context, font, status.getString(), left, 16, available, 0xFFF2EDE5);
        String lives = selected.lives() < 0 ? "∞" : Integer.toString(selected.lives());
        var vitals = selected.healthPercent() >= 0 ? message("vitals", lives, selected.healthPercent())
                : message("lives", lives);
        var matrices = context.getMatrices();
        float fit = Math.min(1f, available / (float) Math.max(1, font.getWidth(vitals)));
        matrices.push();
        try {
            matrices.translate(left, 27, 0);
            matrices.scale(fit, fit, 1);
            context.drawTextWithShadow(font, vitals, 0, 0, 0xFFE5DCD0);
        } finally {
            matrices.pop();
        }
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
