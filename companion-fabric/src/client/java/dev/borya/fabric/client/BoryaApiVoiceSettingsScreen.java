package dev.borya.fabric.client;

import static dev.borya.fabric.client.BoryaApiScreen.label;

import dev.borya.fabric.network.CompanionVoiceSettingsPackets.Reply;
import dev.borya.fabric.network.CompanionVoiceSettingsPackets.Request;
import dev.borya.fabric.network.CompanionVoiceSettingsPackets.Values;
import java.util.Optional;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.Text;

final class BoryaApiVoiceSettingsScreen extends Screen {
    private final Screen parent;
    private Values draft;
    private Text name = Text.empty();
    private Text status = label("loading");
    private boolean requested;
    private boolean pending;

    BoryaApiVoiceSettingsScreen(Screen parent) {
        super(label("selected_voice"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (!requested) {
            requested = true;
            if (ClientPlayNetworking.canSend(Request.ID)) {
                ClientPlayNetworking.send(new Request(Optional.empty()));
            } else {
                status = label("voice_unavailable");
            }
        }
        int left = width / 2 - 100;
        int top = height / 2 - 43;
        if (draft != null) {
            button("speech_" + draft.speech(), left, top, 99, () -> {
                draft = new Values(draft.companion(), !draft.speech(), draft.meow(), draft.volume());
                rebuild();
            });
            button("meow_" + draft.meow(), left + 101, top, 99, () -> {
                draft = new Values(draft.companion(), draft.speech(), !draft.meow(), draft.volume());
                rebuild();
            });
            addDrawableChild(new SliderWidget(left, top + 23, 200, 20, label("volume", draft.volume()), draft.volume() / 100d) {
                @Override protected void updateMessage() { setMessage(label("volume", draft.volume())); }
                @Override protected void applyValue() {
                    draft = new Values(draft.companion(), draft.speech(), draft.meow(), (int) Math.round(value * 100));
                }
            }).active = !pending;
            button("save", left, top + 52, 99, () -> {
                if (ClientPlayNetworking.canSend(Request.ID)) {
                    status = label("checking");
                    pending = true;
                    ClientPlayNetworking.send(new Request(Optional.of(draft)));
                    rebuild();
                }
            });
        }
        addDrawableChild(ButtonWidget.builder(label("back"), b -> close())
                .dimensions(left + 101, top + 52, 99, 20).build());
    }

    private void button(String key, int x, int y, int w, Runnable callback) {
        addDrawableChild(ButtonWidget.builder(label(key), b -> callback.run()).dimensions(x, y, w, 20).build()).active = !pending;
    }

    void accept(Reply packet) {
        status = packet.saved() ? label("saved") : pending ? label("voice_stale") : Text.empty();
        pending = false;
        draft = packet.settings().orElse(null);
        name = dev.borya.fabric.network.CompanionDialoguePackets.speakerLabel(packet.name(), packet.modId());
        if (draft == null) {
            status = label("voice_unavailable");
        }
        rebuild();
    }

    private void rebuild() {
        clearChildren();
        init();
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 73, 0xFFFFD28B);
        context.drawCenteredTextWithShadow(textRenderer, name, width / 2, height / 2 - 58, 0xFFF0DAAE);
        context.drawCenteredTextWithShadow(textRenderer, status, width / 2, height / 2 + 39, 0xFFFFD28B);
    }

    @Override public boolean shouldPause() { return false; }
    @Override public void close() { client.setScreen(parent); }
}
