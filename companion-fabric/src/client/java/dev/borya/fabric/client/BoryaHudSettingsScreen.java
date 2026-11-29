package dev.borya.fabric.client;

import dev.borya.fabric.client.BoryaHudSettings.Animation;
import dev.borya.fabric.client.BoryaHudSettings.Background;
import dev.borya.fabric.client.BoryaHudSettings.Layout;
import dev.borya.fabric.client.BoryaHudSettings.Mode;
import dev.borya.fabric.client.BoryaHudSettings.NotificationFrequency;
import dev.borya.fabric.client.BoryaHudSettings.Position;
import dev.borya.fabric.client.BoryaHudSettings.Scale;
import dev.borya.fabric.client.BoryaHudSettings.Visibility;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.text.Text;

final class BoryaHudSettingsScreen extends Screen {
    private enum Section { APPEARANCE, BEHAVIOR, IDENTIFIERS }

    private final Screen parent;
    private final BoryaHudSettings settings;
    private Section section = Section.APPEARANCE;
    private Mode mode;
    private Visibility visibility;
    private Position position;
    private Scale scale;
    private Background background;
    private Animation animation;
    private NotificationFrequency notifications;
    private BoryaDisplayId displayId;
    private boolean saveFailed;
    private int top;
    private int actionsY;

    BoryaHudSettingsScreen(Screen parent, BoryaHudSettings settings) {
        super(label("title"));
        this.parent = parent;
        this.settings = settings;
        loadDraft(settings.current());
    }

    @Override
    protected void init() {
        int step = Math.clamp((height - 38) / 5, 20, 24);
        top = Math.max(0, (height - 38 - 5 * step) / 2);
        int firstControlY = top + 14;
        actionsY = firstControlY + 5 * step;
        int controlWidth = Math.min(width - 12, 240);
        int left = (width - controlWidth) / 2;
        var sectionButton = addDrawableChild(CyclingButtonWidget.<Section>builder(value -> option("section", value))
                .values(Section.values()).initially(section)
                .build(left, firstControlY, controlWidth, 20, label("section"), (button, value) -> {
                    section = value;
                    clearAndInit();
                }));
        setInitialFocus(sectionButton);
        int y = firstControlY + step;
        if (section == Section.APPEARANCE) {
            cycle("mode", Mode.values(), mode, left, y, controlWidth, value -> mode = value);
            cycle("position", Position.values(), position, left, y + step, controlWidth, value -> position = value);
            cycle("scale", Scale.values(), scale, left, y + 2 * step, controlWidth,
                    value -> label("percent", value.percent), value -> scale = value);
            cycle("background", Background.values(), background, left, y + 3 * step, controlWidth,
                    value -> background = value);
        } else if (section == Section.BEHAVIOR) {
            cycle("visibility", Visibility.values(), visibility, left, y, controlWidth, value -> visibility = value)
                    .setTooltip(Tooltip.of(label("visibility.hint")));
            cycle("animation", Animation.values(), animation, left, y + step, controlWidth, value -> animation = value);
            cycle("notifications", NotificationFrequency.values(), notifications, left, y + 2 * step, controlWidth,
                    value -> notifications = value).setTooltip(Tooltip.of(label("notifications.hint")));
        } else {
            cycle("display_id", BoryaDisplayId.values(), displayId, left, y, controlWidth, value -> displayId = value)
                    .setTooltip(Tooltip.of(label("display_id.hint")));
        }

        int buttonWidth = (controlWidth - 8) / 3;
        addDrawableChild(ButtonWidget.builder(label("defaults"), button -> {
            loadDraft(BoryaHudSettings.DEFAULT);
            saveFailed = false;
            clearAndInit();
        }).dimensions(left, actionsY, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.cancel"), button -> close())
                .dimensions(left + buttonWidth + 4, actionsY, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.done"), button -> {
            saveFailed = !settings.save(new Layout(mode, visibility, position, scale, background, animation, notifications, displayId));
            if (!saveFailed) {
                close();
            }
        }).dimensions(left + controlWidth - buttonWidth, actionsY, buttonWidth, 20).build());
    }

    private <E extends Enum<E>> CyclingButtonWidget<E> cycle(String key, E[] values, E selected,
            int left, int y, int width, Consumer<E> update) {
        return cycle(key, values, selected, left, y, width, value -> option(key, value), update);
    }

    private <E extends Enum<E>> CyclingButtonWidget<E> cycle(String key, E[] values, E selected,
            int left, int y, int width, Function<E, Text> name, Consumer<E> update) {
        return addDrawableChild(CyclingButtonWidget.builder(name).values(values).initially(selected)
                .build(left, y, width, 20, label(key), (button, value) -> update.accept(value)));
    }

    private void loadDraft(Layout source) {
        mode = source.mode();
        visibility = source.visibility();
        position = source.position();
        scale = source.scale();
        background = source.background();
        animation = source.animation();
        notifications = source.notifications();
        displayId = source.displayId();
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        boolean singleLine = actionsY + 32 > height;
        Text heading = singleLine && saveFailed ? label("save_failed") : title;
        context.drawCenteredTextWithShadow(textRenderer, heading, width / 2, top,
                singleLine && saveFailed ? 0xFFFF9090 : 0xFFEACB97);
        if (!singleLine && saveFailed) {
            context.drawCenteredTextWithShadow(textRenderer, label("save_failed"), width / 2, actionsY + 22, 0xFFFF9090);
        }
    }

    @Override
    public void close() {
        client.setScreen(parent);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private static Text option(String key, Enum<?> value) {
        return label(key + "." + value.name().toLowerCase(Locale.ROOT));
    }

    private static Text label(String key, Object... args) {
        return Text.translatable("screen.boryansk.hud." + key, args);
    }
}
