package dev.borya.fabric.client;

import dev.borya.companion.CompanionCard.LifeFilter;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Details;
import dev.borya.fabric.network.CompanionMenuPackets.DimensionScope;
import dev.borya.fabric.network.CompanionMenuPackets.FilteredCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.QuickAction;
import dev.borya.fabric.network.CompanionMenuPackets.QuickActionRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Result;
import dev.borya.fabric.network.CompanionMenuPackets.View;
import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import dev.borya.fabric.network.CompanionWheelPackets.Open;
import dev.borya.fabric.network.CompanionWheelPackets.Snapshot;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.entity.LivingEntity;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;
import net.minecraft.util.Util;

final class BoryaWheelScreen extends Screen {
    private static final long REPLY_TIMEOUT_MS = 5_000;
    private static final long REQUEST_GAP_MS = 250;
    private static final int BUTTON_HEIGHT = 20;
    private static final int GOLD = 0xFFEACB97;
    private static final int MUTED = 0xFFC6BEB2;
    private static final int PANEL = 0xE51C1918;
    private static final int TRIM = 0xFF927250;

    private final BoryaHudSettings settings;
    private final BoryaCenterSettings centerSettings;
    private final Consumer<UUID> onInteraction;
    private final Optional<EntityReference> aimedAt;
    private final long openedAt = Util.getMeasuringTimeMs();
    private ButtonWidget skills;
    private ButtonWidget recall;
    private ButtonWidget stop;
    private ButtonWidget resume;
    private UUID pending;
    private UUID actionTarget;
    private long sentAt;
    private boolean opened;
    private boolean retryView;
    private boolean triedAgain;
    private boolean quickActionsSupported;
    private Details selected;
    private EntityReference portrait;
    private Text feedback;

    private int centerX;
    private int centerY;
    private int sideRadius;
    private int verticalRadius;
    private int buttonWidth;
    private int plateWidth;
    private int plateHeight;

    BoryaWheelScreen(BoryaHudSettings settings, BoryaCenterSettings centerSettings, Consumer<UUID> onInteraction,
            Optional<EntityReference> aimedAt) {
        super(label("title"));
        this.settings = settings;
        this.centerSettings = centerSettings;
        this.onInteraction = onInteraction;
        this.aimedAt = aimedAt;
    }

    @Override
    protected void init() {
        centerX = width / 2;
        centerY = height / 2 - 8;
        buttonWidth = Math.clamp((width - 110) / 2, 52, 94);
        plateWidth = Math.clamp(width - 2 * (buttonWidth + 8) - 8, 76, 170);
        sideRadius = (plateWidth + buttonWidth) / 2 + 8;
        verticalRadius = Math.clamp(height / 2 - 28, 35, 65);
        plateHeight = Math.clamp(2 * (verticalRadius - 14), 42, 60);
        quickActionsSupported = ClientPlayNetworking.canSend(QuickActionRequest.ID);

        skills = button("skills", () -> client.setScreen(new BoryaSkillsScreen(settings, centerSettings, onInteraction)));
        recall = button("recall", () -> requestAction(QuickAction.RECALL));
        stop = button("stop", () -> requestAction(QuickAction.STOP));
        resume = button("resume", () -> requestAction(QuickAction.RESUME));
        positionButtons(settings.current().animation().durationMs == 0 ? 1f : 0.87f);
        setInitialFocus(skills);

        if (!opened) {
            opened = true;
            requestView();
        }
        updateButtons();
    }

    private ButtonWidget button(String key, Runnable whenPressed) {
        var text = label(key);
        return addDrawableChild(ButtonWidget.builder(shortened(text, buttonWidth - 6), widget -> whenPressed.run())
                .dimensions(0, 0, buttonWidth, BUTTON_HEIGHT).build());
    }

    private void positionButtons(float opening) {
        int xOffset = Math.round(sideRadius * opening);
        int yOffset = Math.round(verticalRadius * opening);
        move(skills, centerX, centerY - yOffset);
        move(recall, centerX + xOffset, centerY);
        move(stop, centerX - xOffset, centerY);
        move(resume, centerX, centerY + yOffset);
    }

    private void move(ButtonWidget button, int x, int y) {
        button.setPosition(x - buttonWidth / 2, y - BUTTON_HEIGHT / 2);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        int duration = settings.current().animation().durationMs;
        float progress = duration == 0 ? 1f : Math.clamp((Util.getMeasuringTimeMs() - openedAt) / (float) duration, 0f, 1f);
        float remaining = 1f - progress;
        positionButtons(1f - 0.13f * remaining * remaining * remaining);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        int left = centerX - plateWidth / 2;
        int right = left + plateWidth;
        int top = centerY - plateHeight / 2;
        int bottom = top + plateHeight;

        // Stepped corners match the block-width trim used around the other companion panels.
        context.fill(left + 5, top, right - 5, bottom, TRIM);
        context.fill(left + 2, top + 3, right - 2, bottom - 3, TRIM);
        context.fill(left, top + 6, right, bottom - 6, TRIM);
        context.fill(left + 5, top + 1, right - 5, bottom - 1, PANEL);
        context.fill(left + 1, top + 6, right - 1, bottom - 6, PANEL);

        if (selected == null) {
            drawFitted(context, title, centerX, centerY - 12, plateWidth - 14, GOLD);
            drawFitted(context, pending != null || retryView ? label("loading") : label("choose"),
                    centerX, centerY + 3, plateWidth - 14, MUTED);
        } else {
            int textX = centerX;
            int textWidth = plateWidth - 14;
            var living = portraitEntity();
            if (living != null) {
                int portraitRight = left + 49;
                int portraitScale = Math.min(19, plateHeight / 3);
                boolean animate = settings.current().animation().durationMs != 0;
                InventoryScreen.drawEntity(context, left + 5, top + 4, portraitRight, bottom - 4,
                        portraitScale, 0.0625f, animate ? mouseX : left + 27, animate ? mouseY : centerY, living);
                int textLeft = portraitRight + 4;
                textWidth = right - 7 - textLeft;
                textX = textLeft + textWidth / 2;
            }
            var card = selected.card();
            String caption = card.symbol().isBlank() ? card.name() : card.symbol() + "  " + card.name();
            var display = settings.current().displayId();
            int first = centerY - 20;
            drawFitted(context, Text.literal(caption), textX, first, textWidth, GOLD);
            if (display == BoryaDisplayId.UUID) {
                String uuid = card.id().toString();
                drawFitted(context, Text.literal(uuid.substring(0, 19)), textX, first + 11, textWidth, MUTED);
                drawFitted(context, Text.literal(uuid.substring(19)), textX, first + 21, textWidth, MUTED);
            } else {
                drawFitted(context, display.label(card.id()), textX, first + 16, textWidth, MUTED);
            }
            drawFitted(context, BoryaClient.lifeStatus(selected.status()), textX, first + 32, textWidth, 0xFFF2EDE5);
        }
        Text message = pending != null && selected != null ? label("loading") : feedback;
        if (message != null) {
            int lineWidth = Math.min(300, width - 12);
            var lines = textRenderer.wrapLines(message, lineWidth);
            int y = centerY + verticalRadius + BUTTON_HEIGHT / 2 + 6;
            for (var line : lines) {
                if (y + textRenderer.fontHeight > height) {
                    break;
                }
                context.drawTextWithShadow(textRenderer, line, centerX - textRenderer.getWidth(line) / 2, y, GOLD);
                y += textRenderer.fontHeight + 2;
            }
        }
    }

    private LivingEntity portraitEntity() {
        return selected.status() == Status.ALIVE && plateWidth >= 130 ? BoryaPortrait.resolve(client, portrait) : null;
    }

    private static Request viewRequest() {
        return new Request(UUID.randomUUID(), 0, Action.VIEW, Optional.empty(), Optional.empty());
    }

    private void requestView() {
        if (ClientPlayNetworking.canSend(Open.ID)) {
            var request = new Open(UUID.randomUUID(), aimedAt);
            send(request.ticket(), request, null);
        } else if (aimedAt.isEmpty()) {
            var view = viewRequest();
            send(view.ticket(), view, null);
        } else {
            feedback = label("target_unavailable");
        }
    }

    private void requestAction(QuickAction action) {
        if (selected == null || !actionsReady() || action == QuickAction.RECALL && selected.status() != Status.ALIVE) {
            return;
        }
        var view = viewRequest();
        var filter = new FilteredCatalogRequest(new CatalogRequest(view, ""), LifeFilter.ALL, DimensionScope.ALL);
        UUID target = selected.card().id();
        send(view.ticket(), new QuickActionRequest(filter, target, action), target);
    }

    private void send(UUID ticket, CustomPayload payload, UUID target) {
        if (!ClientPlayNetworking.canSend(payload.getId())) {
            feedback = label("server_unavailable");
            return;
        }
        pending = ticket;
        actionTarget = target;
        sentAt = Util.getMeasuringTimeMs();
        feedback = null;
        ClientPlayNetworking.send(payload);
        updateButtons();
    }

    void accept(Snapshot snapshot) {
        var reply = snapshot.reply();
        if (!reply.ticket().equals(pending)) {
            return;
        }
        accept(reply);
        portrait = selected == null ? null : snapshot.portrait().orElse(null);
    }

    void accept(Reply reply) {
        if (!reply.ticket().equals(pending)) {
            return;
        }
        UUID target = actionTarget;
        pending = null;
        actionTarget = null;
        if (reply.result() == Result.THROTTLED && target == null && !triedAgain) {
            triedAgain = true;
            retryView = true;
            return;
        }
        if (reply.result() != Result.THROTTLED) {
            var updated = reply.view().flatMap(View::selected).orElse(null);
            boolean matching = target == null || updated != null && target.equals(updated.card().id());
            if (!matching || updated == null || selected == null || !updated.card().id().equals(selected.card().id())) {
                portrait = null;
            }
            selected = matching ? updated : null;
        }
        switch (reply.result()) {
            case VIEWED -> feedback = null;
            case SELECTED -> {
                if (selected != null) {
                    onInteraction.accept(selected.card().id());
                }
                feedback = null;
            }
            case NO_ACCESS -> feedback = target == null && aimedAt.isPresent() ? label("target_denied") : result(reply.result());
            case RECALLED, STOPPED, STOP_CLEARED -> {
                if (selected != null && target != null) {
                    onInteraction.accept(target);
                    feedback = result(reply.result());
                } else {
                    feedback = label("selection_changed");
                }
            }
            default -> feedback = result(reply.result());
        }
        updateButtons();
    }

    @Override
    public void tick() {
        long elapsed = Util.getMeasuringTimeMs() - sentAt;
        if (retryView && elapsed >= REQUEST_GAP_MS) {
            retryView = false;
            requestView();
        } else if (pending != null && elapsed >= REPLY_TIMEOUT_MS) {
            pending = null;
            actionTarget = null;
            selected = null;
            portrait = null;
            feedback = label("timeout");
        }
        updateButtons();
    }

    private boolean actionsReady() {
        return quickActionsSupported && pending == null && Util.getMeasuringTimeMs() - sentAt >= REQUEST_GAP_MS;
    }

    private void updateButtons() {
        if (skills == null) {
            return;
        }
        skills.active = pending == null && !retryView && Util.getMeasuringTimeMs() - sentAt >= REQUEST_GAP_MS;
        boolean canAct = selected != null && actionsReady();
        boolean canRecall = canAct && selected.status() == Status.ALIVE;
        setAvailable(recall, canRecall, canAct ? label("recall_unavailable") : disabledReason());
        setAvailable(stop, canAct, disabledReason());
        setAvailable(resume, canAct, disabledReason());
    }

    private Text disabledReason() {
        if (!quickActionsSupported) {
            return label("server_unavailable");
        }
        return selected == null && pending == null && !retryView ? label("choose") : null;
    }

    private static void setAvailable(ButtonWidget button, boolean available, Text reason) {
        if (button.active != available || !available && reason != null && button.getTooltip() == null) {
            button.active = available;
            button.setTooltip(available || reason == null ? null : Tooltip.of(reason));
        }
    }

    private void drawFitted(DrawContext context, Text text, int x, int y, int maxWidth, int color) {
        int textWidth = textRenderer.getWidth(text);
        if (textWidth <= maxWidth) {
            context.drawCenteredTextWithShadow(textRenderer, text, x, y, color);
            return;
        }
        float scale = maxWidth / (float) textWidth;
        var matrices = context.getMatrices();
        matrices.push();
        try {
            matrices.translate(x, y, 0);
            matrices.scale(scale, scale, 1);
            context.drawCenteredTextWithShadow(textRenderer, text, 0, 0, color);
        } finally {
            matrices.pop();
        }
    }

    private Text shortened(Text text, int maxWidth) {
        return textRenderer.getWidth(text) <= maxWidth ? text
                : Text.literal(textRenderer.trimToWidth(text.getString(), maxWidth - textRenderer.getWidth("…")) + "…");
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private static Text result(Result result) {
        return Text.translatable("screen.boryansk.skills.result." + result.name().toLowerCase(Locale.ROOT));
    }

    private static Text label(String key) {
        return Text.translatable("screen.boryansk.wheel." + key);
    }
}
