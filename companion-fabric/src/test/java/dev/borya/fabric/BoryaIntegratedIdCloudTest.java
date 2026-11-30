package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.CommandDispatcher;
import com.sun.net.httpserver.HttpServer;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionIds;
import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.CompanionSnapshotCodec;
import dev.borya.companion.ai.AiProvider;
import dev.borya.companion.ai.AiProvider.Language;
import dev.borya.companion.ai.AiProvider.Message;
import dev.borya.companion.ai.AiProvider.Reply;
import dev.borya.companion.ai.AiProvider.Request;
import dev.borya.companion.ai.AiProvider.Role;
import dev.borya.companion.ai.AiRouter;
import dev.borya.companion.ai.ChatAddress;
import dev.borya.companion.ai.OpenAiCompatibleProvider;
import dev.borya.companion.net.ProviderHttp;
import dev.borya.companion.voice.CharacterBudget;
import dev.borya.companion.voice.CharacterBudget.Spending;
import dev.borya.companion.voice.GroqSttProvider;
import dev.borya.fabric.BoryaCloudAdminSocket.Result;
import dev.borya.fabric.BoryaCloudConfig.Mode;
import dev.borya.fabric.BoryaCloudConfig.Profile;
import dev.borya.fabric.BoryaCloudConfig.Provider;
import dev.borya.fabric.BoryaCloudConfig.Settings;
import dev.borya.fabric.BoryaCloudConfig.Stage;
import dev.borya.fabric.BoryaCloudConfig.StageSettings;
import dev.borya.fabric.BoryaCommandConfirmation.Operation;
import dev.borya.fabric.network.CompanionCloudConsent;
import dev.borya.fabric.network.CompanionDialoguePackets;
import dev.borya.fabric.network.CompanionDialoguePackets.Thinking;
import dev.borya.fabric.network.CompanionPttPackets.State;
import dev.borya.fabric.network.CompanionPttPackets.Target;
import dev.borya.fabric.network.CompanionPttPackets.Transcript;
import dev.borya.fabric.network.CompanionPttPackets.TranscriptStatus;
import dev.borya.fabric.network.CompanionVoiceSettingsPackets;
import io.netty.buffer.Unpooled;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BoryaIntegratedIdCloudTest {
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    @TempDir
    Path tempDir;

    @Test
    void cloudPacketsAndSpeakerLabelsUseModIdAndEnforceBounds() {
        var companion = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444");
        var turn = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        var modId = "Борянский хан3";
        var name = "Борянский хан";

        assertThrows(NullPointerException.class,
                () -> new CompanionVoiceSettingsPackets.Reply(Optional.empty(), name, null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new CompanionVoiceSettingsPackets.Reply(Optional.empty(), name,
                        "x".repeat(CompanionIds.MAX_ID_LENGTH + 1), false));
        assertThrows(IllegalArgumentException.class,
                () -> new CompanionVoiceSettingsPackets.Reply(Optional.empty(), "n".repeat(65), modId, false));

        var voiceValues = new CompanionVoiceSettingsPackets.Values(companion, true, false, 64);
        var voiceReply = new CompanionVoiceSettingsPackets.Reply(Optional.of(voiceValues), name, modId, true);
        var thinking = new Thinking(turn, companion, modId, name);
        var pttState = new State(attempt, Optional.of(new Target(companion, modId, name)));
        var transcript = new Transcript(attempt, TranscriptStatus.OK, "Привет, " + modId + "!");

        var buf = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            CompanionVoiceSettingsPackets.Reply.CODEC.encode(buf, voiceReply);
            var decodedVoice = CompanionVoiceSettingsPackets.Reply.CODEC.decode(buf);
            assertEquals(voiceReply, decodedVoice);
            assertEquals(modId, decodedVoice.modId());

            Thinking.CODEC.encode(buf, thinking);
            var decodedThinking = Thinking.CODEC.decode(buf);
            assertEquals(thinking, decodedThinking);
            assertEquals(modId, decodedThinking.modId());

            State.CODEC.encode(buf, pttState);
            var decodedPtt = State.CODEC.decode(buf);
            assertEquals(pttState, decodedPtt);
            assertEquals(modId, decodedPtt.target().orElseThrow().modId());

            Transcript.CODEC.encode(buf, transcript);
            assertEquals(transcript, Transcript.CODEC.decode(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }

        String label = CompanionDialoguePackets.speakerLabel(name, modId).getString();
        Text caption = CompanionDialoguePackets.caption(name, modId, "На месте.");
        var captionContent = (TranslatableTextContent) caption.getContent();
        String captionSpeaker = ((Text) captionContent.getArgs()[0]).getString();
        assertEquals("chat.boryansk.reply", captionContent.getKey());
        assertTrue(label.contains(modId));
        assertTrue(captionSpeaker.contains(modId));
        assertFalse(UUID_PATTERN.matcher(label).find());
        assertFalse(UUID_PATTERN.matcher(captionSpeaker).find());
        assertFalse(label.contains("aaaaaaaa"));
        assertFalse(captionSpeaker.contains("aaaaaaaa"));
    }

    @Test
    void worldStateV1MigrationPreservesUniqueModIdsVoiceSettingsAndDisambiguation() {
        SharedConstants.createGameVersion();
        UUID ownerA = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID ownerB = UUID.fromString("22222222-2222-2222-2222-222222222222");

        var initial = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        var first = initial.create(UUID.fromString("00000001-0000-0000-0000-000000000001"), ownerA, Optional.of(ownerA), "Botya");
        var second = initial.create(UUID.fromString("00000002-0000-0000-0000-000000000002"), ownerA, Optional.of(ownerA), "Botya");
        var khan = initial.create(UUID.fromString("00000003-0000-0000-0000-000000000003"), ownerA, Optional.of(ownerA), "Борянский хан");
        var foreign = initial.create(UUID.fromString("00000004-0000-0000-0000-000000000004"), ownerB, Optional.of(ownerB), "Мурка");
        assertTrue(initial.select(ownerA, second.id()));

        var v2Snapshot = initial.snapshot();
        var v1Snapshot = new CompanionRegistry.Snapshot(1, v2Snapshot.companions(), v2Snapshot.selections(),
                false, v2Snapshot.favorites(), null);
        var legacyNbt = new NbtCompound();
        legacyNbt.putByteArray("registry", CompanionSnapshotCodec.encode(v1Snapshot));

        var migrated = BoryaWorldState.read(legacyNbt, DynamicRegistryManager.EMPTY);
        assertTrue(migrated.registry().idsMigrated());
        String firstId = migrated.registry().modId(first.id()).orElseThrow();
        String secondId = migrated.registry().modId(second.id()).orElseThrow();
        String khanId = migrated.registry().modId(khan.id()).orElseThrow();
        String foreignId = migrated.registry().modId(foreign.id()).orElseThrow();
        assertEquals(4, java.util.Set.of(firstId, secondId, khanId, foreignId).size());
        assertTrue(firstId.startsWith("Botya"));
        assertTrue(secondId.startsWith("Botya"));
        assertTrue(khanId.startsWith("Борянский хан"));
        assertTrue(foreignId.startsWith("Мурка"));

        assertTrue(migrated.setVoice(ownerA, second.id(), new BoryaVoiceSettings(false, true, 42)));
        assertFalse(migrated.setVoice(ownerB, second.id(), BoryaVoiceSettings.DEFAULT));

        var savedNbt = migrated.writeNbt(new NbtCompound(), DynamicRegistryManager.EMPTY);
        var reloaded = BoryaWorldState.read(savedNbt, DynamicRegistryManager.EMPTY);
        assertFalse(reloaded.registry().idsMigrated());
        assertEquals(firstId, reloaded.registry().modId(first.id()).orElseThrow());
        assertEquals(secondId, reloaded.registry().modId(second.id()).orElseThrow());
        assertEquals(khanId, reloaded.registry().modId(khan.id()).orElseThrow());
        assertEquals(foreignId, reloaded.registry().modId(foreign.id()).orElseThrow());
        assertEquals(Optional.of(second.id()), reloaded.registry().selected(ownerA).map(CompanionCard::companionId));
        assertEquals(new BoryaVoiceSettings(false, true, 42), reloaded.voice(second.id()));
        assertEquals(BoryaVoiceSettings.DEFAULT, reloaded.voice(first.id()));

        // Mod ID exact addressing wins over ambiguous duplicate name
        assertEquals(Optional.of(second.id()), BoryaCompanionIds.resolve(reloaded.registry(), "\"" + secondId + "\""));
        assertEquals(Optional.of(khan.id()), BoryaCompanionIds.resolve(reloaded.registry(), "\"" + khanId + "\""));
        assertTrue(BoryaCompanionIds.resolve(reloaded.registry(), second.id().toString()).isEmpty());
        String[] words = ChatAddress.words(secondId + ", проверь сундук");
        assertEquals(0, ChatAddress.score(words, secondId));
        assertTrue(ChatAddress.score(words, firstId) != 0);
        assertEquals(-1, ChatAddress.score(words, khanId));
    }

    @Test
    void cloudFirstDefaultsEnforceExplicitOptInNoImplicitLocalFallbackAndSecretMasking() {
        var defaults = BoryaCloudConfig.defaults();
        for (var stage : Stage.values()) {
            var stageSettings = defaults.stages().get(stage);
            assertNotNull(stageSettings);
            assertEquals(Mode.CLOUD, stageSettings.mode());
            assertTrue(stageSettings.cloud().enabled());
            assertFalse(stageSettings.local().enabled());
            assertTrue(ProviderHttp.isLoopback(stageSettings.local().uri()));
        }

        // With no key in default Cloud config, provider is unavailable (no silent local fallback)
        var llm = defaults.stages().get(Stage.LLM);
        if (BoryaApiProviders.key(llm.cloud(), true).isEmpty()) {
            assertFalse(BoryaApiProviders.available(llm.cloud(), true));
        }
        assertFalse(BoryaApiProviders.available(llm.local(), false));

        // Non-loopback local endpoints and arbitrary cloud hosts fail closed
        assertThrows(IllegalArgumentException.class, () -> {
            var stages = new EnumMap<Stage, StageSettings>(defaults.stages());
            var stt = stages.get(Stage.STT);
            stages.put(Stage.STT, new StageSettings(Mode.LOCAL, stt.cloud(), new Profile(Provider.VOSK,
                    "https://example.com/transcribe", "vosk", "", "ru", 6, 20, 1800, false, "", true)));
            new Settings(stages);
        });

        var withSecret = new EnumMap<Stage, StageSettings>(defaults.stages());
        withSecret.put(Stage.LLM, new StageSettings(Mode.CLOUD,
                llm.cloud().withSecret("sk-super-secret-token"), llm.local()));
        var full = new Settings(withSecret);
        assertFalse(llm.cloud().withSecret("sk-super-secret-token").toString().contains("sk-super-secret-token"));
        var masked = Result.settings(full, 7L);
        assertEquals("", masked.settings().stages().get(Stage.LLM).cloud().secret());
        assertEquals(7L, masked.revision());

        // Cloud consent bits stay independent for STT(1), LLM(2), TTS(4)
        var consentPacket = new CompanionCloudConsent(
                CompanionCloudConsent.STT | CompanionCloudConsent.LLM | CompanionCloudConsent.TTS);
        assertEquals(7, consentPacket.mask());
    }

    @Test
    void stubHttpFlowRecordsMetricsRespectsAtomicMoneyCapAndBuildsModIdCommands() throws Exception {
        SharedConstants.createGameVersion();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                byte[] body = ("{\"choices\":[{\"message\":{\"content\":\"Я рядом!\"}}],"
                        + "\"usage\":{\"prompt_tokens\":14,\"completion_tokens\":6}}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.createContext("/openai/v1/audio/transcriptions", exchange -> {
            try (exchange) {
                byte[] body = "{\"text\":\"Борянский хан3, привет\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var http = new ProviderHttp()) {
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var llmBudget = new CharacterBudget(tempDir.resolve("llm.budget"), 100, new Spending(20, 10));
            var metrics = new BoryaProviderMetrics();
            var chatProvider = new OpenAiCompatibleProvider(http, "cloud-chat",
                    base.resolve("/v1/chat/completions"), "llama-3.3-70b-versatile",
                    () -> Optional.of("fixture-key"), Duration.ofSeconds(3),
                    OpenAiCompatibleProvider.TokenLimit.COMPLETION_TOKENS);
            var sttProvider = new GroqSttProvider(http, base.resolve("/openai/v1/audio/transcriptions"),
                    "fixture-key", "whisper-large-v3-turbo", "ru", Duration.ofSeconds(3));

            String transcript = metrics.observe(Stage.STT, false, () -> sttProvider.transcribe(new byte[]{1, 2, 3, 4}));
            assertEquals("Борянский хан3, привет", transcript);
            assertEquals(BoryaProviderMetrics.Outcome.OK, metrics.last(Stage.STT, false).outcome());

            var chatRequest = new Request(Language.RU, "Ты кот Боря.", List.of(new Message(Role.USER, transcript)), 64);
            try (var router = new AiRouter(1, 2, List.of(new AiRouter.Profile(new AiProvider() {
                @Override public String id() { return chatProvider.id(); }
                @Override public Scope scope() { return Scope.CLOUD; }
                @Override public Reply complete(Request request) throws Failure, InterruptedException {
                    try {
                        if (!llmBudget.reserve(1)) {
                            metrics.limit(Stage.LLM, false);
                            throw new Failure(Issue.RATE_LIMITED);
                        }
                    } catch (java.io.IOException e) {
                        throw new Failure(Issue.UNAVAILABLE);
                    }
                    return metrics.dialogue(false, () -> chatProvider.complete(request));
                }
            }, 4, 30)))) {
                var denied = router.complete(chatRequest, false).get(5, TimeUnit.SECONDS);
                assertTrue(denied.profileId().isEmpty());
                assertEquals(Optional.of(AiProvider.Issue.CLOUD_CONSENT_REQUIRED),
                        denied.attempts().getFirst().issue());

                var first = router.complete(chatRequest, true).get(5, TimeUnit.SECONDS);
                assertEquals(Optional.of("cloud-chat"), first.profileId());
                assertEquals("Я рядом!", first.reply().text());
                assertEquals(20L, metrics.last(Stage.LLM, false).tokens().inputTokens()
                        + metrics.last(Stage.LLM, false).tokens().outputTokens());

                var second = router.complete(chatRequest, true).get(5, TimeUnit.SECONDS);
                assertEquals(Optional.of("cloud-chat"), second.profileId());
                assertEquals("Я рядом!", second.reply().text());

                var capped = router.complete(chatRequest, true).get(5, TimeUnit.SECONDS);
                assertTrue(capped.profileId().isEmpty());
                assertEquals(Optional.of(AiProvider.Issue.RATE_LIMITED), capped.attempts().getFirst().issue());
                assertEquals(BoryaProviderMetrics.Outcome.LIMIT, metrics.last(Stage.LLM, false).outcome());
                assertEquals(20L, llmBudget.reservation().reservedMicros());
            }
        } finally {
            server.stop(0);
        }

        // Command tree + confirmation tokens remain free of UUID exposure
        var dispatcher = new CommandDispatcher<ServerCommandSource>();
        BoryaCommands.register(dispatcher);
        assertTrue(dispatcher.parse("boryan talk \"Борянский хан3\" Привет!", null).getExceptions().isEmpty());
        var confirmations = new BoryaCommandConfirmation();
        UUID actor = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        UUID target = UUID.fromString("12345678-1234-1234-1234-123456789012");
        String token = confirmations.issueForActor(actor, new Object(), Operation.REMOVE, target, "ok", 10, 600);
        assertFalse(UUID_PATTERN.matcher(token).find());
        assertFalse(token.contains("12345678"));
    }
}
