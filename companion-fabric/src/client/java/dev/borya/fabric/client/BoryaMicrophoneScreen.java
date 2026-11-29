package dev.borya.fabric.client;

import static dev.borya.fabric.client.BoryaApiScreen.label;

import dev.borya.companion.voice.SttProvider;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sound.sampled.LineUnavailableException;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

final class BoryaMicrophoneScreen extends Screen {
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private final Screen parent;
    private Text status = Text.empty();

    BoryaMicrophoneScreen(Screen parent) {
        super(label("microphone"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int x = width / 2 - 110;
        int y = height / 2 - 34;
        addDrawableChild(ButtonWidget.builder(deviceName(), button -> {
            var choices = new ArrayList<String>();
            choices.add("");
            BoryaMicrophone.devices().stream().map(BoryaMicrophone::deviceId).distinct().forEach(choices::add);
            try {
                BoryaMicrophone.select(choices.get((choices.indexOf(BoryaMicrophone.selection()) + 1) % choices.size()));
                button.setMessage(deviceName());
            } catch (IOException failure) {
                status = label("save_failed");
            }
        }).dimensions(x, y, 220, 20).build());
        addDrawableChild(ButtonWidget.builder(label("mic_test"), button -> test())
                .dimensions(x, y + 25, 220, 20).build());
        addDrawableChild(ButtonWidget.builder(label("back"), button -> close())
                .dimensions(x, y + 61, 220, 20).build());
    }

    private Text deviceName() {
        String selected = BoryaMicrophone.selection();
        return selected.isEmpty() ? label("mic_default") : Text.literal(textRenderer.trimToWidth(selected, 210));
    }

    private void test() {
        if (!BUSY.compareAndSet(false, true)) {
            return;
        }
        status = label("checking");
        Thread.ofPlatform().daemon().name("borya-microphone-test").start(() -> {
            byte[] samples = new byte[SttProvider.SAMPLE_RATE * 2];
            Text result;
            try {
                int length = BoryaMicrophone.capture(samples, () -> true, () -> {});
                int peak = 0;
                for (int i = 0; i < length; i += 2) {
                    peak = Math.max(peak, Math.abs((short) ((samples[i] & 255) | (samples[i + 1] << 8))));
                }
                result = label("mic_level", length / 32, peak * 100 / 32768);
            } catch (LineUnavailableException | IllegalArgumentException | SecurityException failure) {
                result = label("audio_failed");
            } finally {
                Arrays.fill(samples, (byte) 0);
                BUSY.set(false);
            }
            Text measured = result;
            client.execute(() -> status = measured);
        });
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 50, 0xFFFFD28B);
        context.drawCenteredTextWithShadow(textRenderer, status, width / 2, height / 2 + 15, 0xFFFFD28B);
    }

    @Override public boolean shouldPause() { return false; }
    @Override public void close() { client.setScreen(parent); }
}
