package dev.borya.fabric.client;

import dev.borya.companion.CompanionProfile;
import dev.borya.companion.CompanionProfile.Appearance;
import dev.borya.companion.CompanionProfile.Personality;
import dev.borya.companion.CompanionProfile.Preset;
import dev.borya.companion.CompanionProfile.Sex;
import dev.borya.fabric.network.CompanionProfilePackets;
import dev.borya.fabric.network.CompanionProfilePackets.Change;
import dev.borya.fabric.network.CompanionProfilePackets.ProfileView;
import dev.borya.fabric.network.CompanionProfilePackets.Reply;
import dev.borya.fabric.network.CompanionProfilePackets.Request;
import dev.borya.fabric.network.CompanionProfilePackets.Result;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.function.ToIntFunction;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.client.gui.widget.EditBoxWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;

final class BoryaProfileScreen extends Screen {
    private static final int PANEL_HEIGHT = 230;
    private static final int GOLD = 0xFFEACB97;
    private static final int MUTED = 0xFFC6BEB2;
    private static final long REQUEST_TIMEOUT_MS = 5_000;
    private static final long RETRY_DELAY_MS = 300;

    private enum Section { APPEARANCE, PERSONALITY }

    private enum ColorSlot {
        FUR(Appearance::furRgb), LEFT_EYE(Appearance::leftEyeRgb), RIGHT_EYE(Appearance::rightEyeRgb),
        COLLAR(Appearance::collarRgb);

        final ToIntFunction<Appearance> color;

        ColorSlot(ToIntFunction<Appearance> color) {
            this.color = color;
        }
    }

    private final BoryaSkillsScreen parent;
    private final UUID target;
    private final BoryaDisplayId displayId;
    private final EnumMap<ColorSlot, String> colors = new EnumMap<>(ColorSlot.class);
    private String modId;
    private String name;
    private Section section = Section.APPEARANCE;
    private ProfileView original;
    private UUID pending;
    private long sentAt;
    private boolean opened;
    private boolean retry;
    private boolean retried;
    private boolean saved;
    private boolean conflicted;
    private CompanionProfile submitted;
    private Text feedback;
    private Sex sex;
    private String symbol;
    private String prompt;
    private int kindness;
    private int courage;
    private int curiosity;
    private int zoom = 36;

    private int left;
    private int top;
    private int panelWidth;
    private int editorLeft;
    private int editorWidth;
    private int previewLeft;
    private int previewWidth;
    private ButtonWidget save;
    private ButtonWidget reload;

    BoryaProfileScreen(BoryaSkillsScreen parent, UUID target, String modId, String name, BoryaDisplayId displayId) {
        super(label("title"));
        this.parent = parent;
        this.target = target;
        this.modId = modId == null ? "" : modId;
        this.displayId = displayId;
        this.name = name;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 12, 432);
        left = (width - panelWidth) / 2;
        top = Math.max(0, (height - PANEL_HEIGHT) / 2);
        editorLeft = left + 10;
        boolean preview = panelWidth >= 302;
        previewWidth = preview ? Math.min(113, panelWidth / 3) : 0;
        editorWidth = panelWidth - 20 - (preview ? previewWidth + 12 : 0);
        previewLeft = editorLeft + editorWidth + 12;
        if (!opened) {
            opened = true;
            request(Optional.empty());
        }
        if (original != null) {
            addSections();
            if (section == Section.APPEARANCE) {
                addAppearance();
            } else {
                addPersonality();
            }
            if (preview && original.portrait().isPresent()) {
                addDrawableChild(ButtonWidget.builder(Text.literal("−"), button -> zoom = Math.max(22, zoom - 4))
                        .dimensions(previewLeft + 8, top + 142, 20, 20).tooltip(Tooltip.of(label("zoom_out"))).build());
                addDrawableChild(ButtonWidget.builder(Text.literal("+"), button -> zoom = Math.min(48, zoom + 4))
                        .dimensions(previewLeft + previewWidth - 28, top + 142, 20, 20)
                        .tooltip(Tooltip.of(label("zoom_in"))).build());
            }
        }

        int footerY = top + 202;
        int buttonWidth = (panelWidth - 32) / 4;
        var reset = addDrawableChild(ButtonWidget.builder(label("reset"), button -> {
            if (section == Section.APPEARANCE) {
                setAppearance(CompanionProfile.defaults().appearance());
            } else {
                setPersonality(CompanionProfile.defaults().personality());
            }
            clearAndInit();
        }).dimensions(editorLeft, footerY, buttonWidth, 20).build());
        reset.active = original != null && pending == null;
        reload = addDrawableChild(ButtonWidget.builder(label("reload"), button -> request(Optional.empty()))
                .dimensions(editorLeft + buttonWidth + 4, footerY, buttonWidth, 20)
                .tooltip(Tooltip.of(label("reload_hint"))).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.cancel"), button -> close())
                .dimensions(editorLeft + 2 * (buttonWidth + 4), footerY, buttonWidth, 20).build());
        save = addDrawableChild(ButtonWidget.builder(label("save"), button -> save())
                .dimensions(editorLeft + 3 * (buttonWidth + 4), footerY, buttonWidth, 20).build());
        updateControls();
    }

    private void addSections() {
        int tabWidth = (editorWidth - 4) / 2;
        for (var tab : Section.values()) {
            var button = addDrawableChild(ButtonWidget.builder(label(key(tab)), widget -> {
                section = tab;
                clearAndInit();
            }).dimensions(editorLeft + tab.ordinal() * (tabWidth + 4), top + 33, tabWidth, 20).build());
            button.active = section != tab && pending == null;
        }
    }

    private void addAppearance() {
        int fieldWidth = Math.min(76, editorWidth / 2);
        int fieldLeft = editorLeft + editorWidth - fieldWidth;
        for (var slot : ColorSlot.values()) {
            var name = label(key(slot));
            var field = textField(name, fieldLeft, top + 58 + slot.ordinal() * 21, fieldWidth, 7);
            field.setTextPredicate(value -> value.matches("#?[0-9a-fA-F]{0,6}"));
            field.setText(colors.get(slot));
            field.setChangedListener(value -> colors.put(slot, value));
        }
        var mark = textField(label("symbol"), fieldLeft, top + 142, fieldWidth, CompanionProfilePackets.MAX_SYMBOL_LENGTH);
        mark.setText(symbol);
        mark.setChangedListener(value -> symbol = value);
        addDrawableChild(CyclingButtonWidget.<Sex>builder(value -> label("sex." + key(value)))
                .values(Sex.values()).initially(sex).build(editorLeft, top + 163, editorWidth, 20, label("sex"),
                        (button, value) -> sex = value));
    }

    private TextFieldWidget textField(Text name, int x, int y, int w, int limit) {
        var field = addDrawableChild(new TextFieldWidget(textRenderer, x, y, w, 18, name));
        field.setMaxLength(limit);
        return field;
    }

    private void addPersonality() {
        var matching = matchingPreset();
        var preset = addDrawableChild(CyclingButtonWidget.<Preset>builder(value -> label("preset." + key(value)))
                .values(Preset.values()).initially(matching.orElse(Preset.KIND))
                .build(editorLeft, top + 58, editorWidth, 20, label("preset"),
                        (button, value) -> {
                            var traits = value.personality();
                            kindness = traits.kindness();
                            courage = traits.courage();
                            curiosity = traits.curiosity();
                            clearAndInit();
                        }));
        showMatchingPreset(preset);
        addTrait("kindness", top + 80, kindness, value -> {
            kindness = value;
            showMatchingPreset(preset);
        });
        addTrait("courage", top + 101, courage, value -> {
            courage = value;
            showMatchingPreset(preset);
        });
        addTrait("curiosity", top + 122, curiosity, value -> {
            curiosity = value;
            showMatchingPreset(preset);
        });
        var promptField = addDrawableChild(new EditBoxWidget(textRenderer, editorLeft, top + 154, editorWidth, 30,
                label("prompt_hint"), label("prompt")));
        promptField.setMaxLength(CompanionProfilePackets.MAX_PROMPT_LENGTH);
        promptField.setText(prompt);
        promptField.setChangeListener(value -> prompt = value);
    }

    private Optional<Preset> matchingPreset() {
        return Arrays.stream(Preset.values()).filter(value -> {
            var traits = value.personality();
            return kindness == traits.kindness() && courage == traits.courage() && curiosity == traits.curiosity();
        }).findFirst();
    }

    private void showMatchingPreset(CyclingButtonWidget<Preset> button) {
        matchingPreset().ifPresentOrElse(button::setValue, () -> button.setMessage(label("preset.custom")));
    }

    private void addTrait(String key, int y, int initial, IntConsumer changed) {
        addDrawableChild(new SliderWidget(editorLeft, y, editorWidth, 19, label(key, initial), initial / 100d) {
            @Override
            protected void updateMessage() {
                setMessage(label(key, (int) Math.round(value * 100)));
            }

            @Override
            protected void applyValue() {
                changed.accept((int) Math.round(value * 100));
            }
        });
    }

    private void setAppearance(Appearance source) {
        for (var slot : ColorSlot.values()) {
            colors.put(slot, String.format(Locale.ROOT, "#%06X", slot.color.applyAsInt(source)));
        }
        sex = source.sex();
        symbol = source.symbol();
    }

    private void setPersonality(Personality source) {
        kindness = source.kindness();
        courage = source.courage();
        curiosity = source.curiosity();
        prompt = source.prompt();
    }

    private CompanionProfile draft() {
        try {
            return new CompanionProfile(new Appearance(color(ColorSlot.FUR), color(ColorSlot.LEFT_EYE),
                    color(ColorSlot.RIGHT_EYE), color(ColorSlot.COLLAR), symbol, sex),
                    new Personality(kindness, courage, curiosity, prompt));
        } catch (IllegalArgumentException invalidInput) {
            return null;
        }
    }

    private int color(ColorSlot slot) {
        String value = colors.get(slot);
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (value.length() != 6) {
            throw new IllegalArgumentException("Expected six hexadecimal digits");
        }
        return Integer.parseInt(value, 16);
    }

    private void save() {
        if (original == null || conflicted || pending != null) {
            return;
        }
        var draft = draft();
        if (draft != null && !draft.equals(original.profile())) {
            request(Optional.of(new Change(original.profile(), draft)));
        }
    }

    private void request(Optional<Change> change) {
        if (!ClientPlayNetworking.canSend(Request.ID)) {
            feedback = label("result.world_unavailable");
            return;
        }
        pending = UUID.randomUUID();
        sentAt = Util.getMeasuringTimeMs();
        submitted = change.map(Change::updated).orElse(null);
        feedback = label("loading");
        ClientPlayNetworking.send(new Request(pending, target, change));
    }

    void accept(Reply reply) {
        if (!reply.ticket().equals(pending)) {
            return;
        }
        pending = null;
        if (reply.result() == Result.THROTTLED && submitted == null && original == null && !retried) {
            retry = true;
            retried = true;
            return;
        }
        feedback = reply.result() == Result.VIEWED ? null : label("result." + key(reply.result()));
        switch (reply.result()) {
            case VIEWED, SAVED -> {
                var view = reply.view().filter(value -> target.equals(value.target())).orElse(null);
                if (view == null) {
                    original = null;
                    feedback = label("result.no_access");
                } else {
                    if (reply.result() == Result.SAVED) {
                        saved = true;
                    }
                    boolean keepDraft = submitted != null && !submitted.equals(draft());
                    original = view;
                    conflicted = false;
                    modId = view.modId();
                    name = view.name();
                    if (!keepDraft) {
                        setAppearance(view.profile().appearance());
                        setPersonality(view.profile().personality());
                    }
                }
            }
            case CONFLICT -> conflicted = true;
            case NO_ACCESS -> original = null;
            default -> { }
        }
        clearAndInit();
    }

    @Override
    public void tick() {
        long elapsed = Util.getMeasuringTimeMs() - sentAt;
        if (retry && elapsed >= RETRY_DELAY_MS) {
            retry = false;
            request(Optional.empty());
        } else if (pending != null && elapsed >= REQUEST_TIMEOUT_MS) {
            pending = null;
            feedback = label("timeout");
        }
        updateControls();
    }

    private void updateControls() {
        reload.active = pending == null && !retry;
        if (original == null || conflicted || pending != null) {
            save.active = false;
        } else {
            var profile = draft();
            save.active = profile != null && !profile.equals(original.profile());
        }
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        int right = left + panelWidth;
        context.fill(left, top, right, top + PANEL_HEIGHT, 0xF21C1918);
        context.fill(left, top, right, top + 2, 0xFF927250);
        draw(context, label("heading", name), editorLeft, top + 8, panelWidth - 20, GOLD);
        draw(context, displayId.label(modId, target), editorLeft, top + 20, panelWidth - 20, MUTED);
        if (original != null) {
            if (section == Section.APPEARANCE) {
                int labelWidth = editorWidth - Math.min(76, editorWidth / 2) - 6;
                for (var slot : ColorSlot.values()) {
                    draw(context, label(key(slot)), editorLeft, top + 63 + slot.ordinal() * 21, labelWidth, MUTED);
                }
                draw(context, label("symbol"), editorLeft, top + 147, labelWidth, MUTED);
            } else {
                draw(context, label("prompt"), editorLeft, top + 143, editorWidth, MUTED);
            }
            if (previewWidth > 0) {
                drawPreview(context, mouseX, mouseY);
            }
        }
        var status = original != null && draft() == null ? label("invalid_draft") : feedback;
        if (status != null) {
            draw(context, status, editorLeft, top + 189, panelWidth - 20, GOLD);
        }
    }

    private void drawPreview(DrawContext context, int mouseX, int mouseY) {
        int right = previewLeft + previewWidth;
        context.fill(previewLeft, top + 33, right, top + 140, 0xFF100E0D);
        draw(context, label("model"), previewLeft + 5, top + 38, previewWidth - 10, MUTED);
        var living = BoryaPortrait.resolve(client, original.portrait().orElse(null));
        if (living == null) {
            context.drawTextWrapped(textRenderer, label("model_unavailable"), previewLeft + 5, top + 56,
                    previewWidth - 10, MUTED);
        } else {
            InventoryScreen.drawEntity(context, previewLeft + 4, top + 50, right - 4, top + 138,
                    zoom, 0.0625f, mouseX, mouseY, living);
        }
        if (section == Section.APPEARANCE) {
            drawPalette(context, label("before"), top + 168, original.profile().appearance());
            var profile = draft();
            drawPalette(context, label("draft"), top + 180, profile == null ? null : profile.appearance());
        }
    }

    private void drawPalette(DrawContext context, Text label, int y, Appearance appearance) {
        draw(context, label, previewLeft + 4, y, previewWidth - 51, MUTED);
        int x = previewLeft + previewWidth - 45;
        for (var slot : ColorSlot.values()) {
            int color = appearance == null ? 0xFF514339 : 0xFF000000 | slot.color.applyAsInt(appearance);
            context.fill(x, y, x + 8, y + 8, color);
            x += 10;
        }
    }

    private void draw(DrawContext context, Text text, int x, int y, int available, int color) {
        if (textRenderer.getWidth(text) > available) {
            text = Text.literal(textRenderer.trimToWidth(text.getString(),
                    Math.max(0, available - textRenderer.getWidth("…"))) + "…");
        }
        context.drawTextWithShadow(textRenderer, text, x, y, color);
    }

    @Override
    public void close() {
        if (pending != null && submitted != null) {
            return;
        }
        if (saved) {
            parent.refreshProfile();
        }
        client.setScreen(parent);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private static String key(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static Text label(String key, Object... arguments) {
        return Text.translatable("screen.boryansk.profile." + key, arguments);
    }
}
