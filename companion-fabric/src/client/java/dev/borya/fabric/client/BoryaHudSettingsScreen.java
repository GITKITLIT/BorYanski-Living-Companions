package dev.borya.fabric.client;

import dev.borya.fabric.client.BoryaHudSettings.Background;
import dev.borya.fabric.client.BoryaHudSettings.Layout;
import dev.borya.fabric.client.BoryaHudSettings.Mode;
import dev.borya.fabric.client.BoryaHudSettings.Position;
import dev.borya.fabric.client.BoryaHudSettings.Scale;
import java.util.Locale;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.text.Text;

final class BoryaHudSettingsScreen extends Screen {
    private final Screen parent;
    private final BoryaHudSettings settings;
    private Layout draft;
    private boolean saveFailed;
    private int top;
    private int actionsY;

    BoryaHudSettingsScreen(Screen parent, BoryaHudSettings settings) {
        super(label("title"));
        this.parent = parent;
        this.settings = settings;
        draft = settings.current();
    }

    @Override
    protected void init() {
        int step = Math.clamp((height - 51) / 4, 20, 24);
        top = Math.max(0, (height - 51 - 4 * step) / 2);
        int firstControlY = top + 16;
        actionsY = firstControlY + 4 * step + 4;
        int controlWidth = Math.min(width - 12, 240);
        int left = (width - controlWidth) / 2;
        var mode = addDrawableChild(CyclingButtonWidget.<Mode>builder(value -> label("mode." + key(value)))
                .values(Mode.values()).initially(draft.mode())
                .build(left, firstControlY, controlWidth, 20, label("mode"),
                        (button, value) -> draft = new Layout(value, draft.position(), draft.scale(), draft.background())));
        var position = addDrawableChild(CyclingButtonWidget.<Position>builder(value -> label("position." + key(value)))
                .values(Position.values()).initially(draft.position())
                .build(left, firstControlY + step, controlWidth, 20, label("position"),
                        (button, value) -> draft = new Layout(draft.mode(), value, draft.scale(), draft.background())));
        var scale = addDrawableChild(CyclingButtonWidget.<Scale>builder(value -> label("percent", value.percent))
                .values(Scale.values()).initially(draft.scale())
                .build(left, firstControlY + 2 * step, controlWidth, 20, label("scale"),
                        (button, value) -> draft = new Layout(draft.mode(), draft.position(), value, draft.background())));
        var background = addDrawableChild(CyclingButtonWidget.<Background>builder(value -> label("background." + key(value)))
                .values(Background.values()).initially(draft.background())
                .build(left, firstControlY + 3 * step, controlWidth, 20, label("background"),
                        (button, value) -> draft = new Layout(draft.mode(), draft.position(), draft.scale(), value)));
        int buttonWidth = (controlWidth - 8) / 3;
        addDrawableChild(ButtonWidget.builder(label("defaults"), button -> {
            draft = BoryaHudSettings.DEFAULT;
            mode.setValue(draft.mode());
            position.setValue(draft.position());
            scale.setValue(draft.scale());
            background.setValue(draft.background());
        }).dimensions(left, actionsY, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.cancel"), button -> close())
                .dimensions(left + buttonWidth + 4, actionsY, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.done"), button -> {
            saveFailed = !settings.save(draft);
            if (!saveFailed) {
                close();
            }
        }).dimensions(left + controlWidth - buttonWidth, actionsY, buttonWidth, 20).build());
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, top, 0xFFEACB97);
        if (saveFailed) {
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

    private static String key(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static Text label(String key, Object... args) {
        return Text.translatable("screen.boryansk.hud." + key, args);
    }
}
