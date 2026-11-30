package dev.borya.fabric.client;

import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.voice.PcmAudio;
import dev.borya.companion.voice.CharacterBudget.Spending;
import dev.borya.fabric.BoryaCloudAdministration;
import dev.borya.fabric.BoryaCloudAdminSocket;
import dev.borya.fabric.BoryaCloudAdminSocket.Operation;
import dev.borya.fabric.BoryaCloudAdminSocket.Request;
import dev.borya.fabric.BoryaCloudAdminSocket.Result;
import java.nio.file.Path;
import dev.borya.fabric.BoryaCloudAdministration.Catalog;
import dev.borya.fabric.BoryaCloudConfig.Mode;
import dev.borya.fabric.BoryaCloudConfig.Profile;
import dev.borya.fabric.BoryaCloudConfig.Provider;
import dev.borya.fabric.BoryaCloudConfig.Settings;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import dev.borya.fabric.BoryaCloudConfig.StageSettings;
import dev.borya.fabric.network.CompanionCloudConsent;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

public final class BoryaApiScreen extends Screen {
    private static final AtomicBoolean AUDIO_TEST_BUSY = new AtomicBoolean();
    private final Screen parent;
    private Path remoteAdmin;
    private long adminRevision;
    private Settings baseline;
    private Stage stage = Stage.STT;
    private boolean local;
    private boolean limits;
    private boolean clearKey;
    private String pendingKey = "";
    private boolean initialized;
    private boolean pending;
    private int consent = -1;
    private int x;
    private int boxWidth;
    private int fieldsY;
    private Text status = label("loading");
    private Text usageDetail = Text.empty();
    private Text spendingDetail = Text.empty();
    private final EnumMap<Field, TextFieldWidget> inputs = new EnumMap<>(Field.class);
    private final EnumMap<Stage, StageSettings> draft = new EnumMap<>(Stage.class);
    private List<String> catalog = List.of();
    private int catalogIndex;
    private Catalog catalogType = Catalog.MODELS;

    private enum Field {
        ENDPOINT(512), MODEL(128), VOICE(64), LANGUAGE(2), KEY(2048), TIMEOUT(2), RATE(3), BUDGET(8), CALL_COST(10), MONTH_COST(10);
        final int max;
        Field(int max) { this.max = max; }
        Text title() { return label(name().toLowerCase(java.util.Locale.ROOT)); }
    }

    public BoryaApiScreen(Screen parent) {
        super(label("title"));
        this.parent = parent;
    }

    /** Entry point for the companion center. */
    public static void open(Screen parent) {
        MinecraftClient.getInstance().setScreen(new BoryaApiScreen(parent));
    }

    @Override
    protected void init() {
        boxWidth = Math.min(width - 20, 470);
        x = (width - boxWidth) / 2;
        fieldsY = 61;
        inputs.clear();
        if (!initialized) {
            initialized = true;
            if (ClientPlayNetworking.canSend(CompanionCloudConsent.ID)) {
                ClientPlayNetworking.send(new CompanionCloudConsent(CompanionCloudConsent.READ));
            }
            remoteAdmin = remoteAddress();
            if (client.player != null && (client.getServer() != null || remoteAdmin != null)) {
                request(new Request(Operation.READ, null, null, null, false, false, null, null, null, 0),
                        () -> BoryaCloudAdministration.read(client.getServer(), client.player.getUuid()), this::remoteSettings)
                        .whenComplete((result, error) ->
                        client.execute(() -> {
                            if (client.currentScreen == this) {
                                if (error == null) {
                                    reset(result);
                                } else {
                                    status = label(remoteAdmin == null ? "remote" : "remote_unavailable");
                                }
                                rebuild();
                            }
                        }));
            } else {
                status = label("remote");
            }
        }
        button(label("back"), x, height - 28, boxWidth / 4, this::close);
        button(label("microphone"), x + boxWidth / 4 + 4, height - 28, boxWidth / 4, () -> {
            if (remember()) {
                client.setScreen(new BoryaMicrophoneScreen(this));
            }
        });
        button(label("selected_voice"), x + boxWidth * 3 / 4, baseline == null ? 111 : height - 77, boxWidth / 4, () -> {
            if (remember()) {
                client.setScreen(new BoryaApiVoiceSettingsScreen(this));
            }
        });
        if (baseline == null) {
            for (var choice : Stage.values()) {
                int bit = 1 << choice.ordinal();
                button(consentLabel(choice, bit), x, 39 + choice.ordinal() * 23, boxWidth, () -> toggleConsent(bit));
            }
            return;
        }
        tabs();
        if (height < 222) {
            status = label("small");
            return;
        }
        var current = draft.get(stage);
        var profile = local ? current.local() : current.cloud();
        fields(profile);
        int cell = boxWidth / 4;
        int actionY = height - 52;
        button(label("catalog"), x, actionY, cell - 2, this::loadCatalog);
        button(label(stage == Stage.TTS && catalog.isEmpty() ? "preview" : "use_item"), x + cell, actionY, cell - 2,
                stage == Stage.TTS ? this::ttsAction : this::useCatalogItem).active = stage == Stage.TTS || !catalog.isEmpty();
        button(label("save"), x + 2 * cell, actionY, cell - 2, this::save);
        consentButton = button(consentLabel(stage, 1 << stage.ordinal()), x + 3 * cell, actionY, boxWidth - 3 * cell,
                () -> toggleConsent(1 << stage.ordinal()));
        button(label("reset_profile"), x + 2 * cell + 4, height - 28, cell - 4, this::resetProfile);
        button(label(limits ? "connection" : "limits"), x + 3 * cell, height - 28, boxWidth - 3 * cell,
                () -> change(() -> limits = !limits, false));
    }

    private void tabs() {
        int cell = boxWidth / 3;
        for (var choice : Stage.values()) {
            var title = Text.literal(choice.name()).formatted(choice == stage
                    ? net.minecraft.util.Formatting.GOLD : net.minecraft.util.Formatting.WHITE);
            button(title, x + choice.ordinal() * cell, 18, cell - 2, () -> {
                if (choice != stage) {
                    change(() -> { stage = choice; local = false; limits = false; }, true);
                }
            });
        }
        int quarter = boxWidth / 4;
        var current = draft.get(stage);
        var profile = local ? current.local() : current.cloud();
        button(label("mode_" + current.mode().name()), x, 40, quarter - 2, () -> change(() ->
                replace(new StageSettings(next(current.mode()), current.cloud(), current.local())), false));
        button(label(local ? "profile_local" : "profile_cloud"), x + quarter, 40, quarter - 2,
                () -> change(() -> local = !local, true));
        button(Text.literal(profile.provider().name()), x + 2 * quarter, 40, quarter - 2, () -> change(() -> {
            var choices = Arrays.stream(Provider.values()).filter(provider -> provider.usable(stage, local)).toList();
            var old = currentProfile();
            Provider provider = choices.get((choices.indexOf(old.provider()) + 1) % choices.size());
            setProfile(new Profile(provider, old.endpoint(), old.model(), old.voice(), old.language(),
                    old.timeoutSeconds(), old.ratePerMinute(), old.monthlyLimit(), old.completionTokens(), "", old.enabled(), old.spending()));
        }, true));
        button(label(profile.enabled() ? "enabled" : "disabled"), x + 3 * quarter, 40, boxWidth - 3 * quarter,
                () -> change(() -> {
                    var old = currentProfile();
                    setProfile(new Profile(old.provider(), old.endpoint(), old.model(), old.voice(), old.language(),
                            old.timeoutSeconds(), old.ratePerMinute(), old.monthlyLimit(), old.completionTokens(), "", !old.enabled(), old.spending()));
                }, false));
    }

    private void fields(Profile profile) {
        if (limits) {
            input(Field.TIMEOUT, "" + profile.timeoutSeconds(), 0, 0, false);
            input(Field.RATE, "" + profile.ratePerMinute(), 1, 0, false);
            input(Field.BUDGET, "" + profile.monthlyLimit(), 2, 0, false);
            if (!local) {
                input(Field.CALL_COST, "" + profile.spending().perCallMicros(), 1, 1, false);
                input(Field.MONTH_COST, "" + profile.spending().monthlyMicros(), 2, 1, false);
            }
            button(label("usage"), x + boxWidth / 2 + 6, fieldsY + (local ? 42 : 62), boxWidth / 2 - 14, () -> {
                if (saved()) {
                    probe(Catalog.USAGE);
                }
            });
            if (stage == Stage.LLM) {
                button(label(profile.completionTokens() ? "completion_tokens" : "legacy_tokens"),
                        x + boxWidth / 2 + 6, fieldsY + 2, boxWidth / 2 - 14, () -> change(() -> {
                            var old = currentProfile();
                            setProfile(new Profile(old.provider(), old.endpoint(), old.model(), old.voice(), old.language(),
                                    old.timeoutSeconds(), old.ratePerMinute(), old.monthlyLimit(), !old.completionTokens(), "", old.enabled(), old.spending()));
                        }, false));
            }
            return;
        }
        input(Field.ENDPOINT, profile.endpoint(), 0, 0, true);
        input(Field.MODEL, profile.model(), 1, 0, stage != Stage.TTS);
        if (stage == Stage.TTS) {
            input(Field.VOICE, profile.voice(), 1, 1, false);
        }
        if (!local && stage != Stage.LLM) {
            input(Field.LANGUAGE, profile.language(), 2, 1, false);
        }
        if (!local || profile.provider() == Provider.OPENAI_COMPATIBLE) {
            input(Field.KEY, pendingKey, 2, 0, false);
            {
                int y = stage == Stage.LLM ? fieldsY + 42 : fieldsY + 63;
                button(label(clearKey ? "key_clearing" : "clear_key"), x + boxWidth / 2 + 6, y,
                        boxWidth / 2 - 14, () -> {
                            clearKey = !clearKey;
                            pendingKey = "";
                            inputs.get(Field.KEY).setText("");
                            status = label(clearKey ? "key_clearing" : "key_unchanged");
                        });
            }
        }
    }

    private void input(Field field, String value, int row, int column, boolean wide) {
        int cell = boxWidth / 2;
        int left = x + 8 + column * cell;
        int labelWidth = Math.min(65, cell / 2);
        var widget = new TextFieldWidget(textRenderer, left + labelWidth, fieldsY + row * 20 + 2,
                (wide ? boxWidth : cell) - 17 - labelWidth, 19, field.title()) {
            @Override
            public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
                if (field == Field.KEY && Screen.hasControlDown()
                        && (keyCode == GLFW.GLFW_KEY_C || keyCode == GLFW.GLFW_KEY_X)) {
                    return true;
                }
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
        };
        if (field == Field.CALL_COST || field == Field.MONTH_COST) {
            widget.setTooltip(net.minecraft.client.gui.tooltip.Tooltip.of(label("money_help")));
        }
        widget.setMaxLength(field.max);
        widget.setText(value);
        if (field != Field.KEY) {
            widget.setCursorToStart(false);
        }
        if (field == Field.KEY) {
            widget.setRenderTextProvider((visible, offset) -> Text.literal("•".repeat(visible.length())).asOrderedText());
            widget.setPlaceholder(label("key_placeholder"));
            widget.setChangedListener(key -> {
                pendingKey = key;
                if (!key.isEmpty()) {
                    clearKey = false;
                }
            });
        }
        inputs.put(field, addDrawableChild(widget));
    }

    private void change(Runnable change, boolean switchProfile) {
        if (pending || !remember()) {
            return;
        }
        String typedKey = key();
        if (switchProfile && (!typedKey.isEmpty() || clearKey)) {
            status = label("save_key_first");
            return;
        }
        change.run();
        usageDetail = Text.empty();
        spendingDetail = Text.empty();
        if (switchProfile) {
            catalog = List.of();
        }
        rebuild();
        if (inputs.containsKey(Field.KEY)) {
            inputs.get(Field.KEY).setText(typedKey);
        }
    }

    private boolean remember() {
        if (baseline == null || inputs.isEmpty()) {
            return true;
        }
        var old = currentProfile();
        try {
            setProfile(new Profile(old.provider(), value(Field.ENDPOINT, old.endpoint()), value(Field.MODEL, old.model()),
                    value(Field.VOICE, old.voice()), value(Field.LANGUAGE, old.language()),
                    number(Field.TIMEOUT, old.timeoutSeconds()), number(Field.RATE, old.ratePerMinute()),
                    number(Field.BUDGET, old.monthlyLimit()), old.completionTokens(), "", old.enabled(),
                    new Spending(number(Field.MONTH_COST, old.spending().monthlyMicros()),
                            number(Field.CALL_COST, old.spending().perCallMicros()))));
            return true;
        } catch (IllegalArgumentException failure) {
            status = label("invalid");
            return false;
        }
    }

    private int number(Field field, int fallback) { return Integer.parseInt(value(field, "" + fallback)); }
    private String value(Field field, String fallback) { return inputs.containsKey(field) ? inputs.get(field).getText() : fallback; }
    private String key() { return pendingKey.strip(); }

    private void resetProfile() {
        if (baseline == null || pending) {
            return;
        }
        var defaults = dev.borya.fabric.BoryaCloudConfig.defaults().stages().get(stage);
        var profile = local ? defaults.local() : defaults.cloud();
        setProfile(new Profile(profile.provider(), profile.endpoint(), profile.model(), profile.voice(), profile.language(),
                profile.timeoutSeconds(), profile.ratePerMinute(), profile.monthlyLimit(), profile.completionTokens(), "", false));
        pendingKey = "";
        clearKey = true;
        status = label("profile_removed");
        rebuild();
    }

    private Profile currentProfile() {
        var current = draft.get(stage);
        return local ? current.local() : current.cloud();
    }

    private void setProfile(Profile profile) {
        var current = draft.get(stage);
        replace(new StageSettings(current.mode(), local ? current.cloud() : profile, local ? profile : current.local()));
    }

    private void replace(StageSettings settings) { draft.put(stage, settings); }

    private void reset(Settings settings) {
        baseline = settings;
        draft.clear();
        draft.putAll(settings.stages());
        catalog = List.of();
        status = label("ready");
        usageDetail = Text.empty();
        spendingDetail = Text.empty();
    }

    private Path remoteAddress() {
        var entry = client.getCurrentServerEntry();
        var game = System.getenv("BORYA_CLOUD_ADMIN_GAME");
        var path = System.getenv("BORYA_CLOUD_ADMIN_SOCKET");
        if (client.getServer() != null || entry == null || game == null || !game.equals(entry.address)
                || path == null || path.isBlank()) {
            return null;
        }
        try {
            return Path.of(path);
        } catch (java.nio.file.InvalidPathException invalid) {
            return null;
        }
    }

    private <T> CompletableFuture<T> request(Request request,
            java.util.function.Supplier<CompletableFuture<T>> localAction, java.util.function.Function<Result, T> decode) {
        return remoteAdmin == null ? localAction.get() : BoryaCloudAdminSocket.request(remoteAdmin, request)
                .thenApply(decode).thenApply(java.util.Objects::requireNonNull);
    }

    private Settings remoteSettings(Result result) {
        adminRevision = result.revision();
        return result.settings();
    }

    private void save() {
        if (pending || !remember()) {
            return;
        }
        try {
            var settings = new Settings(draft);
            var newKey = key();
            currentProfile().withSecret(newKey);
            pending = true;
            request(new Request(Operation.SAVE, baseline, settings, stage, local, clearKey, newKey, null, null, adminRevision),
                    () -> BoryaCloudAdministration.save(client.getServer(), client.player.getUuid(), baseline,
                            settings, stage, local, clearKey, newKey), this::remoteSettings)
                    .whenComplete((result, error) -> client.execute(() -> {
                        pending = false;
                        if (client.currentScreen == this) {
                            if (error == null) {
                                clearKey = false;
                                pendingKey = "";
                                reset(result);
                                status = label("saved");
                                rebuild();
                            } else {
                                status = label("save_failed");
                            }
                        }
                    }));
        } catch (IllegalArgumentException failure) {
            status = label("invalid");
        }
    }

    private void loadCatalog() {
        if (pending || !saved()) {
            return;
        }
        if (stage == Stage.TTS && !local) {
            client.setScreen(new BoryaApiCatalogScreen(this));
        } else {
            probe(Catalog.MODELS);
        }
    }

    void probe(Catalog query) {
        if (pending) {
            return;
        }
        pending = true;
        status = label("checking");
        usageDetail = Text.empty();
        spendingDetail = Text.empty();
        request(new Request(Operation.PROBE, null, null, stage, local, false, null, query, null, 0),
                () -> BoryaCloudAdministration.probe(client.getServer(), client.player.getUuid(), stage, local, query),
                Result::probe).whenComplete((result, error) -> client.execute(() -> {
                    pending = false;
                    if (client.currentScreen != this) {
                        return;
                    }
                    if (error != null) {
                        status = label("probe_failed");
                        return;
                    }
                    if (query == Catalog.USAGE && result.reserved() != null) {
                        showUsage(result);
                        return;
                    }
                    catalogType = query;
                    catalog = result.ids();
                    catalogIndex = 0;
                    status = result.used() >= 0 && result.limit() >= 0
                            ? label("quota", result.used(), result.limit(), result.milliseconds())
                            : label("http", result.status(), result.milliseconds(), catalog.size());
                    if (query != Catalog.QUOTA && error == null) {
                        rebuild();
                    }
                }));
    }

    private void showUsage(BoryaCloudAdministration.Probe result) {
        var reserved = result.reserved();
        status = label("usage_summary", reserved.month(), reserved.used(), reserved.limit(), label("unit_" + stage));
        if (!local) {
            spendingDetail = reserved.limitMicros() > 0
                    ? label("money_reserved", reserved.reservedMicros(), reserved.limitMicros())
                    : label("money_unset");
        }
        var last = result.last();
        if (last == null) {
            usageDetail = label("usage_none");
        } else if (last.httpStatus() > 0) {
            usageDetail = label("usage_http", last.httpStatus(), last.milliseconds());
        } else if (last.input() >= 0) {
            usageDetail = label("usage_tokens", last.milliseconds(), last.input(), last.output());
        } else if (!last.issue().isEmpty()) {
            usageDetail = label("usage_last", last.issue(), last.milliseconds());
        } else if (last.milliseconds() < 0) {
            usageDetail = label("outcome_" + last.outcome());
        } else {
            usageDetail = label("usage_last", label("outcome_" + last.outcome()), last.milliseconds());
        }
    }

    void useCatalogItem() {
        if (catalog.isEmpty()) {
            return;
        }
        var field = inputs.get(catalogType == Catalog.VOICES ? Field.VOICE : Field.MODEL);
        if (field != null) {
            field.setText(catalog.get(catalogIndex++ % catalog.size()));
        }
    }

    private boolean saved() {
        if (!remember() || !draft.equals(baseline.stages()) || !key().isEmpty() || clearKey) {
            status = label("save_first");
            return false;
        }
        return true;
    }

    private void ttsAction() {
        if (catalog.isEmpty()) {
            confirmPreview();
        } else {
            useCatalogItem();
        }
    }

    private void confirmPreview() {
        if (pending || !saved()) {
            return;
        }
        client.setScreen(new ConfirmScreen(confirmed -> {
            client.setScreen(this);
            if (confirmed) {
                preview();
            }
        }, label("preview"), label(local ? "preview_local" : "preview_cloud")));
    }

    private void preview() {
        var language = client.options.language.equals("ru_ru") ? Language.RU : Language.EN;
        pending = true;
        status = label("checking");
        request(new Request(Operation.PREVIEW, null, null, null, local, false, null, null, language, 0),
                () -> BoryaCloudAdministration.preview(client.getServer(), client.player.getUuid(), local, language),
                Result::audio).whenComplete((result, error) -> client.execute(() -> {
                    pending = false;
                    if (client.currentScreen == this) {
                        if (error == null) {
                            runAudioTest(() -> { play(result); return label("preview_done"); });
                        } else {
                            status = label("probe_failed");
                        }
                    }
                }));
    }

    private static void play(PcmAudio audio) throws LineUnavailableException {
        var format = new AudioFormat(audio.sampleRate(), 16, 1, true, false);
        try (var line = AudioSystem.getSourceDataLine(format)) {
            line.open(format);
            line.start();
            var bytes = audio.samples();
            line.write(bytes, 0, bytes.length);
            line.drain();
        }
    }

    private void runAudioTest(java.util.concurrent.Callable<Text> action) {
        if (!AUDIO_TEST_BUSY.compareAndSet(false, true)) {
            return;
        }
        status = label("checking");
        CompletableFuture<Text> result = new CompletableFuture<>();
        Thread.ofPlatform().daemon().name("borya-audio-test").start(() -> {
            try {
                result.complete(action.call());
            } catch (Exception error) {
                result.complete(label("audio_failed"));
            } finally {
                AUDIO_TEST_BUSY.set(false);
            }
        });
        result.thenAccept(message -> client.execute(() -> {
            if (client.currentScreen == this) {
                status = message;
            }
        }));
    }

    private Text consentLabel(Stage stage, int bit) {
        return label(consent < 0 ? "consent_wait" : (consent & bit) == 0 ? "consent_off" : "consent_on", stage.name());
    }

    void acceptConsent(int mask) {
        if (mask >= 0 && mask <= 7 && consent != mask) {
            consent = mask;
            if (baseline == null) {
                rebuild();
            } else if (consentButton != null) {
                consentButton.setMessage(consentLabel(stage, 1 << stage.ordinal()));
            }
        }
    }

    private void toggleConsent(int bit) {
        if (consent < 0 || !ClientPlayNetworking.canSend(CompanionCloudConsent.ID)) {
            return;
        }
        if ((consent & bit) != 0) {
            ClientPlayNetworking.send(new CompanionCloudConsent(consent & ~bit));
            return;
        }
        if (!remember() || !key().isEmpty() || clearKey) {
            status = label("save_key_first");
            return;
        }
        var requestedStage = Stage.values()[Integer.numberOfTrailingZeros(bit)];
        client.setScreen(new ConfirmScreen(confirmed -> {
            client.setScreen(this);
            if (confirmed && ClientPlayNetworking.canSend(CompanionCloudConsent.ID)) {
                ClientPlayNetworking.send(new CompanionCloudConsent(consent | bit));
            }
        }, label("consent_" + requestedStage), label("privacy_" + requestedStage)));
    }

    private void rebuild() {
        clearChildren();
        consentButton = null;
        init();
    }

    static Text label(String name, Object... args) { return Text.translatable("screen.boryansk.api." + name, args); }

    private ButtonWidget button(Text text, int x, int y, int width, Runnable pressed) {
        return addDrawableChild(ButtonWidget.builder(text, button -> pressed.run()).dimensions(x, y, width, 20).build());
    }

    private ButtonWidget consentButton;

    private static Mode next(Mode current) { return Mode.values()[(current.ordinal() + 1) % Mode.values().length]; }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        context.fill(x - 5, 2, x + boxWidth + 5, height - 3, 0xEF21180F);
        context.drawBorder(x - 5, 2, boxWidth + 10, height - 5, 0xFFB68B4A);
        int bottom = baseline == null ? Math.min(height - 35, 140) : height - 55;
        context.fill(x, 62, x + boxWidth, bottom, 0xFF302D29);
        context.fill(x, 62, x + boxWidth, 63, 0xFF635849);
        context.fill(x, bottom - 1, x + boxWidth, bottom, 0xFF171412);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 7, 0xFFFFD28B);
        for (var entry : inputs.entrySet()) {
            var widget = entry.getValue();
            var label = entry.getKey().title().getString();
            context.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(label, Math.min(63, boxWidth / 4 - 2)),
                    x + 8 + (widget.getX() > x + boxWidth / 2 ? boxWidth / 2 : 0), widget.getY() + 5, 0xFFF0DAAE);
        }
        if (baseline != null && limits) {
            int usageWidth = !local && height < 240 ? boxWidth / 2 - 8 : boxWidth - 8;
            context.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(usageDetail.getString(), usageWidth),
                    x + 4, height - 91, 0xFFF0DAAE);
            context.drawTextWithShadow(textRenderer,
                    textRenderer.trimToWidth(spendingDetail.getString(), boxWidth * 3 / 4 - 8),
                    x + 4, height - 77, 0xFFF0DAAE);
        }
        int statusWidth = baseline == null ? boxWidth * 3 / 4 - 12 : boxWidth - 8;
        context.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(status.getString(), statusWidth),
                x + 4, baseline == null ? 115 : Math.max(6, height - 64), 0xFFFFDA93);
    }

    @Override
    public void resize(MinecraftClient client, int width, int height) {
        var typed = key();
        remember();
        super.resize(client, width, height);
        if (inputs.containsKey(Field.KEY)) {
            inputs.get(Field.KEY).setText(typed);
        }
    }

    @Override public boolean shouldPause() { return false; }
    @Override public void close() { client.setScreen(parent); }

}
