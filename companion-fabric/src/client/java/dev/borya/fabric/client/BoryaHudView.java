package dev.borya.fabric.client;

import dev.borya.companion.CompanionLives.Status;
import dev.borya.fabric.client.BoryaHudSettings.Mode;
import dev.borya.fabric.client.BoryaHudSettings.Visibility;
import dev.borya.fabric.network.CompanionHudPackets.Card;
import dev.borya.fabric.network.CompanionHudPackets.Control;
import dev.borya.fabric.network.CompanionHudPackets.Update;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.scoreboard.ScoreboardDisplaySlot;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.Util;

final class BoryaHudView {
    private static final int MARGIN = 8;
    private static final int COMPACT_HEIGHT = 38;
    private static final int DETAILED_HEIGHT = 69;
    private static final int MAX_CARD_WIDTH = 172;
    private static final int TEXT_LEFT = 7;
    private static final int TEXT_RIGHT_PADDING = 6;
    private static final int ID_COLOR = 0xFFC6BEB2;
    private static final int NAME_COLOR = 0xFFEACB97;
    private static final int STATUS_COLOR = 0xFFF2EDE5;
    private static final int VITALS_COLOR = 0xFFE5DCD0;
    private static final Identifier HEART = Identifier.ofVanilla("hud/heart/full");
    private static final int BOTTOM_RESERVED = 78;
    private static final int EFFECTS_RESERVED = 54;
    private static final float MIN_DETAILED_SCALE = 0.55f;
    private static final int LOW_HEALTH_PERCENT = 25;
    private static final int INTERACTION_WINDOW_MS = 5_000;
    private final BoryaHudSettings settings;
    private Visibility visibility;
    private Boolean visibilityOverride;
    private UUID interactionTarget;
    private long interactionUntil;
    private long lastNotificationAt = Long.MIN_VALUE;
    private UUID subscription;
    private Card card;
    private HealthTransition healthTransition;

    BoryaHudView(BoryaHudSettings settings) {
        this.settings = settings;
        visibility = settings.current().visibility();
    }

    void toggle(MinecraftClient client) {
        var player = client.player;
        if (player == null || client.currentScreen != null) {
            return;
        }
        refreshVisibility();
        if (visibility == Visibility.OFF) {
            return;
        }
        if (!ClientPlayNetworking.canSend(Control.ID)) {
            player.sendMessage(message("server_unavailable"), true);
            return;
        }
        if (visibility == Visibility.INTERACTION) {
            boolean dismissed = interactionTarget != null;
            clearInteraction();
            updateSubscription(client);
            player.sendMessage(message(dismissed ? "disabled" : "interaction_only"), true);
            return;
        }
        boolean enabled = !isVisible();
        visibilityOverride = enabled;
        updateSubscription(client);
        player.sendMessage(message(enabled ? "enabled" : "disabled"), true);
    }

    void tick(MinecraftClient client) {
        refreshVisibility();
        if (interactionTarget != null) {
            long now = Util.getMeasuringTimeMs();
            if (interactionUntil == 0 && client.player != null && client.currentScreen == null) {
                interactionUntil = now + INTERACTION_WINDOW_MS;
            } else if (interactionUntil != 0 && now >= interactionUntil) {
                clearInteraction();
            }
        }
        updateSubscription(client);
    }

    void interactedWith(UUID companionId) {
        refreshVisibility();
        if (visibility == Visibility.INTERACTION) {
            interactionTarget = companionId;
            interactionUntil = 0;
        }
    }

    private void clearInteraction() {
        interactionTarget = null;
        interactionUntil = 0;
    }

    private void refreshVisibility() {
        var current = settings.current().visibility();
        if (current != visibility) {
            visibility = current;
            visibilityOverride = null;
            clearInteraction();
        }
    }

    private void updateSubscription(MinecraftClient client) {
        if (client.player == null || !ClientPlayNetworking.canSend(Control.ID)) {
            subscription = null;
            clearCard();
            return;
        }
        boolean alerts = settings.current().notifications().intervalMs > 0;
        boolean requested = switch (visibility) {
            case MANUAL -> alerts || Boolean.TRUE.equals(visibilityOverride);
            case AUTOMATIC -> true;
            case INTERACTION -> alerts || interactionTarget != null;
            case OFF -> false;
        };
        if (requested == (subscription != null)) {
            return;
        }
        var id = requested ? UUID.randomUUID() : subscription;
        subscription = requested ? id : null;
        clearCard();
        ClientPlayNetworking.send(new Control(id, requested));
    }

    private boolean isVisible() {
        return switch (visibility) {
            case MANUAL -> Boolean.TRUE.equals(visibilityOverride);
            case AUTOMATIC -> visibilityOverride == null ? needsAttention(card) : visibilityOverride;
            case INTERACTION -> card != null && card.id().equals(interactionTarget) && interactionUntil != 0;
            case OFF -> false;
        };
    }

    private static boolean needsAttention(Card card) {
        return card != null && switch (card.status()) {
            case ALIVE -> card.healthPercent() >= 0 && card.healthPercent() <= LOW_HEALTH_PERCENT;
            case REVIVING, WAITING_FOR_ITEM, WAITING_FOR_ADMIN -> true;
            case ARCHIVED -> false;
        };
    }

    void accept(Update update, MinecraftClient client) {
        if (!update.subscription().equals(subscription)) {
            return;
        }
        var next = update.card().orElse(null);
        if (next == null) {
            clearCard();
            return;
        }
        int durationMs = settings.current().animation().durationMs;
        if (durationMs == 0 || card == null || !card.id().equals(next.id())
                || card.healthPercent() < 0 || next.healthPercent() < 0) {
            healthTransition = null;
        } else if (card.healthPercent() != next.healthPercent()) {
            long now = Util.getMeasuringTimeMs();
            healthTransition = new HealthTransition(visualHealth(card, now), now, durationMs);
        }
        notifyChange(client, card, next);
        card = next;
    }

    private void notifyChange(MinecraftClient client, Card previous, Card next) {
        var layout = settings.current();
        int intervalMs = layout.notifications().intervalMs;
        if (intervalMs == 0 || layout.visibility() == Visibility.OFF || previous == null
                || !previous.id().equals(next.id()) || client.player == null || client.currentScreen != null
                || client.options.hudHidden) {
            return;
        }
        Text reason;
        if (previous.status() != next.status()) {
            reason = BoryaClient.lifeStatus(next.status());
        } else if (next.status() == Status.ALIVE && previous.healthPercent() > LOW_HEALTH_PERCENT
                && needsAttention(next)) {
            reason = message("low_health");
        } else {
            return;
        }

        long now = Util.getMeasuringTimeMs();
        if (lastNotificationAt != Long.MIN_VALUE && now - lastNotificationAt < intervalMs) {
            return;
        }
        lastNotificationAt = now;
        var font = client.textRenderer;
        int available = client.getWindow().getScaledWidth() - 16;
        var display = layout.displayId();
        if (display == BoryaDisplayId.HIDDEN) {
            int nameWidth = available - font.getWidth(message("alert_hidden", "", reason));
            client.player.sendMessage(message("alert_hidden", trimText(font, next.name(), nameWidth), reason), true);
        } else {
            String id = display.label(next.id()).getString();
            int idWidth = available - font.getWidth(message("alert", "…", "", reason));
            if (display == BoryaDisplayId.UUID && font.getWidth(id) > idWidth) {
                id = BoryaDisplayId.shortUuid(next.id());
            }
            id = trimText(font, id, idWidth);
            int nameWidth = available - font.getWidth(message("alert", "", id, reason));
            client.player.sendMessage(message("alert", trimText(font, next.name(), nameWidth), id, reason), true);
        }
    }

    void reset() {
        subscription = null;
        visibilityOverride = null;
        lastNotificationAt = Long.MIN_VALUE;
        clearInteraction();
        clearCard();
    }

    private void clearCard() {
        card = null;
        healthTransition = null;
    }

    void render(MinecraftClient client, DrawContext context) {
        var selected = card;
        if (selected == null || !isVisible() || client.player == null || client.currentScreen != null
                || client.options.hudHidden) {
            return;
        }
        int screenWidth = context.getScaledWindowWidth();
        int screenHeight = context.getScaledWindowHeight();
        if (screenWidth < 224 || screenHeight < 135) {
            return;
        }
        var layout = settings.current();
        boolean detailed = layout.mode() == Mode.DETAILED;
        boolean showId = layout.displayId() != BoryaDisplayId.HIDDEN;
        Text id = layout.displayId().label(selected.id());
        int lineHeight = showId ? 11 : 0;
        int cardHeight = detailed ? DETAILED_HEIGHT - 11 + lineHeight : COMPACT_HEIGHT + lineHeight;
        float preferredScale = layout.scale().percent / 100f;
        float scale;
        int width;
        boolean alignRight = switch (layout.position()) {
            case TOP_RIGHT, BOTTOM_RIGHT -> true;
            default -> false;
        };
        int minY = MARGIN;
        if (detailed) {
            if (client.options.playerListKey.isPressed()) {
                return;
            }
            alignRight = alignRight && !hasSidebar(client);
            if (alignRight && !client.player.getStatusEffects().isEmpty()) {
                if (screenHeight - BOTTOM_RESERVED - EFFECTS_RESERVED >= cardHeight * MIN_DETAILED_SCALE) {
                    minY = EFFECTS_RESERVED;
                } else {
                    alignRight = false;
                }
            }
            // Keep the detailed panel outside the crosshair, hotbar and status-effect area.
            width = MAX_CARD_WIDTH;
            scale = Math.min(preferredScale, (screenWidth / 2f - 2 * MARGIN) / width);
            scale = Math.min(scale, (screenHeight - BOTTOM_RESERVED - minY) / (float) cardHeight);
            if (scale < MIN_DETAILED_SCALE) {
                return;
            }
        } else {
            scale = Math.min(preferredScale, (screenWidth - 24) / 200f);
            width = Math.min(MAX_CARD_WIDTH, Math.max(100, (int) ((screenWidth - 24) / (2 * scale))));
        }
        int drawnWidth = (int) Math.ceil(width * scale);
        int drawnHeight = (int) Math.ceil(cardHeight * scale);
        int x = alignRight ? screenWidth - drawnWidth - MARGIN : MARGIN;
        int bottomY = Math.max(minY, screenHeight - drawnHeight - BOTTOM_RESERVED);
        int y = switch (layout.position()) {
            case LEFT -> Math.min(screenHeight / 3 + 12, bottomY);
            case TOP_LEFT, TOP_RIGHT -> minY;
            case BOTTOM_LEFT, BOTTOM_RIGHT -> bottomY;
        };
        var matrices = context.getMatrices();
        matrices.push();
        try {
            matrices.translate(x, y, 0);
            matrices.scale(scale, scale, 1);
            renderFrame(context, width, cardHeight, layout.background().color);
            if (detailed) {
                renderDetailed(context, client.textRenderer, selected, width, id, lineHeight,
                        visualHealth(selected, Util.getMeasuringTimeMs()));
            } else {
                renderCompact(context, client.textRenderer, selected, width, id, lineHeight);
            }
        } finally {
            matrices.pop();
        }
    }

    private static boolean hasSidebar(MinecraftClient client) {
        var scoreboard = client.player.getScoreboard();
        var team = client.player.getScoreboardTeam();
        if (team != null) {
            var slot = ScoreboardDisplaySlot.fromFormatting(team.getColor());
            if (slot != null && scoreboard.getObjectiveForSlot(slot) != null) {
                return true;
            }
        }
        return scoreboard.getObjectiveForSlot(ScoreboardDisplaySlot.SIDEBAR) != null;
    }

    private static void renderFrame(DrawContext context, int width, int height, int background) {
        if (background != 0) {
            context.fill(0, 0, width, height, background);
        }
        context.fill(0, 0, 2, height, 0xFF927250);
    }

    private static void renderCompact(DrawContext context, TextRenderer font, Card selected, int width,
            Text id, int lineHeight) {
        int available = width - TEXT_RIGHT_PADDING - TEXT_LEFT;
        draw(context, font, selected.name(), TEXT_LEFT, 5, available, NAME_COLOR);
        if (lineHeight > 0) {
            drawFitted(context, font, id, TEXT_LEFT, 16, available, ID_COLOR);
        }
        draw(context, font, status(selected).getString(), TEXT_LEFT, 16 + lineHeight, available, STATUS_COLOR);
        String lives = lives(selected);
        var vitals = selected.healthPercent() >= 0 ? message("vitals", lives, selected.healthPercent())
                : message("lives", lives);
        drawFitted(context, font, vitals, TEXT_LEFT, 27 + lineHeight, available, VITALS_COLOR);
    }

    private static void renderDetailed(DrawContext context, TextRenderer font, Card selected, int width,
            Text id, int lineHeight, float visualHealth) {
        int right = width - TEXT_RIGHT_PADDING;
        int available = right - TEXT_LEFT;
        draw(context, font, selected.name(), TEXT_LEFT, 5, available, NAME_COLOR);
        if (lineHeight > 0) {
            drawFitted(context, font, id, TEXT_LEFT, 16, available, ID_COLOR);
        }
        context.fill(TEXT_LEFT, 16 + lineHeight, right, 17 + lineHeight, 0x88927250);
        drawFitted(context, font, status(selected), TEXT_LEFT, 20 + lineHeight, available, STATUS_COLOR);
        drawFitted(context, font, message("lives", lives(selected)), TEXT_LEFT, 31 + lineHeight, available, VITALS_COLOR);

        context.drawGuiTexture(HEART, TEXT_LEFT, 42 + lineHeight, 9, 9);
        var health = selected.healthPercent() < 0 ? message("health_unavailable")
                : message("health", selected.healthPercent());
        drawFitted(context, font, health, TEXT_LEFT + 13, 42 + lineHeight, available - 13, VITALS_COLOR);
        if (selected.healthPercent() >= 0) {
            renderMeter(context, TEXT_LEFT, 52 + lineHeight, available, visualHealth / 100f);
        }
    }

    private static void renderMeter(DrawContext context, int x, int y, int width, float fraction) {
        context.fill(x, y, x + width, y + 3, 0xCC100C0C);
        int filled = Math.round(width * fraction);
        if (filled > 0) {
            context.fill(x, y, x + filled, y + 3, 0xFFC65148);
            context.fill(x, y, x + filled, y + 1, 0xFFE97768);
        }
    }

    private static Text status(Card selected) {
        return selected.status() == Status.ALIVE && selected.stopped()
                ? message("stopped") : BoryaClient.lifeStatus(selected.status());
    }

    private static String lives(Card selected) {
        return selected.lives() < 0 ? "∞" : Integer.toString(selected.lives());
    }

    private float visualHealth(Card selected, long now) {
        if (healthTransition == null || settings.current().animation().durationMs == 0) {
            return selected.healthPercent();
        }
        float progress = Math.clamp((now - healthTransition.startedAt()) / (float) healthTransition.durationMs(), 0f, 1f);
        float eased = progress * progress * (3 - 2 * progress);
        return healthTransition.from() + (selected.healthPercent() - healthTransition.from()) * eased;
    }

    private static void drawFitted(DrawContext context, TextRenderer font, Text text, int x, int y,
                                   int width, int color) {
        var matrices = context.getMatrices();
        float fit = Math.min(1f, width / (float) Math.max(1, font.getWidth(text)));
        matrices.push();
        try {
            matrices.translate(x, y, 0);
            matrices.scale(fit, fit, 1);
            context.drawTextWithShadow(font, text, 0, 0, color);
        } finally {
            matrices.pop();
        }
    }

    private static void draw(DrawContext context, TextRenderer font, String text, int x, int y, int width, int color) {
        context.drawTextWithShadow(font, trimText(font, text, width), x, y, color);
    }

    private static String trimText(TextRenderer font, String text, int width) {
        if (font.getWidth(text) <= width) {
            return text;
        }
        int ellipsisWidth = font.getWidth("…");
        return width < ellipsisWidth ? "" : font.trimToWidth(text, width - ellipsisWidth) + "…";
    }

    private static Text message(String key, Object... args) {
        return Text.translatable("hud.boryansk." + key, args);
    }

    private record HealthTransition(float from, long startedAt, int durationMs) {}
}
