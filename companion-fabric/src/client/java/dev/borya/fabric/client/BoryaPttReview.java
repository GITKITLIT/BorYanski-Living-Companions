package dev.borya.fabric.client;

import dev.borya.companion.voice.SttProvider;
import dev.borya.fabric.network.CompanionPttPackets.Target;
import java.util.function.Consumer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

final class BoryaPttReview extends Screen {
    private final Target target;
    private final Consumer<String> send;
    private final Runnable cancel;
    private String draft;
    private ButtonWidget sendButton;
    private TextFieldWidget field;

    BoryaPttReview(Target target, String draft, Consumer<String> send, Runnable cancel) {
        super(BoryaPttClient.text("review"));
        this.target = target;
        this.draft = draft;
        this.send = send;
        this.cancel = cancel;
    }

    @Override
    protected void init() {
        int panel = Math.min(340, width - 24);
        int x = (width - panel) / 2;
        int y = height / 2;
        int half = (panel - 8) / 2;
        sendButton = addDrawableChild(ButtonWidget.builder(BoryaPttClient.text("send"), button -> submit())
                .dimensions(x + panel - half, y + 16, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.cancel"), button -> close())
                .dimensions(x, y + 16, half, 20).build());
        field = addDrawableChild(new TextFieldWidget(textRenderer, x, y - 12, panel, 20, title));
        field.setMaxLength(SttProvider.MAX_TEXT_LENGTH);
        field.setText(draft);
        field.setChangedListener(value -> {
            draft = value;
            sendButton.active = !value.isBlank();
        });
        sendButton.active = !draft.isBlank();
        setInitialFocus(field);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (getFocused() == field && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            submit();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        int panel = Math.min(340, width - 24);
        int y = height / 2;
        int x = (width - panel) / 2;
        context.fill(x - 8, y - 52, x + panel + 8, y + 44, 0xE0201917);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        int panel = Math.min(340, width - 24);
        int y = height / 2;
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, y - 42, 0xFFEACB97);
        String address = BoryaPttClient.text("target", BoryaPttClient.displayTargetId(target), target.name()).getString();
        String fitted = textRenderer.getWidth(address) <= panel ? address
                : textRenderer.trimToWidth(address, panel - textRenderer.getWidth("…")) + "…";
        context.drawCenteredTextWithShadow(textRenderer, fitted, width / 2, y - 26, 0xFFF2EDE5);
    }

    @Override
    public boolean shouldPause() { return false; }

    @Override
    public void close() { cancel.run(); }

    private void submit() {
        if (!draft.isBlank()) {
            send.accept(draft.strip());
        }
    }
}
