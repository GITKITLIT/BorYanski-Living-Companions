package dev.borya.fabric.client;

import dev.borya.fabric.client.BoryaHudSettings.Background;
import dev.borya.fabric.client.BoryaHudSettings.Layout;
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

    BoryaHudSettingsScreen(Screen parent, BoryaHudSettings settings) {
        super(label("title"));
        this.parent = parent;
        this.settings = settings;
        draft = settings.current();
    }

    @Override
    protected void init() {
        top = Math.max(4, (height - 139) / 2);
        int controlWidth = Math.min(width - 12, 240);
        int left = (width - controlWidth) / 2;
        var position = addDrawableChild(CyclingButtonWidget.<Position>builder(value -> label("position." + key(value)))
                .values(Position.values()).initially(draft.position())
                .build(left, top + 16, controlWidth, 20, label("position"),
                        (button, value) -> draft = new Layout(value, draft.scale(), draft.background())));
        var scale = addDrawableChild(CyclingButtonWidget.<Scale>builder(value -> label("percent", value.percent))
                .values(Scale.values()).initially(draft.scale())
                .build(left, top + 40, controlWidth, 20, label("scale"),
                        (button, value) -> draft = new Layout(draft.position(), value, draft.background())));
        var background = addDrawableChild(CyclingButtonWidget.<Background>builder(value -> label("background." + key(value)))
                .values(Background.values()).initially(draft.background())
                .build(left, top + 64, controlWidth, 20, label("background"),
                        (button, value) -> draft = new Layout(draft.position(), draft.scale(), value)));
        int buttonWidth = (controlWidth - 8) / 3;
        addDrawableChild(ButtonWidget.builder(label("defaults"), button -> {
            draft = BoryaHudSettings.DEFAULT;
            position.setValue(draft.position());
            scale.setValue(draft.scale());
            background.setValue(draft.background());
        }).dimensions(left, top + 100, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.cancel"), button -> close())
                .dimensions(left + buttonWidth + 4, top + 100, buttonWidth, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.done"), button -> {
            saveFailed = !settings.save(draft);
            if (!saveFailed) {
                close();
            }
        }).dimensions(left + controlWidth - buttonWidth, top + 100, buttonWidth, 20).build());
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, top, 0xFFEACB97);
        if (saveFailed) {
            context.drawCenteredTextWithShadow(textRenderer, label("save_failed"), width / 2, top + 126, 0xFFFF9090);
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
