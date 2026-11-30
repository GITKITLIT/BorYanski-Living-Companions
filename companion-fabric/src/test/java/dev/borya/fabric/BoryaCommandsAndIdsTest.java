package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import dev.borya.companion.CompanionCard;
import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.CompanionSnapshotCodec;
import dev.borya.fabric.network.CompanionDialoguePackets;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.command.argument.UuidArgumentType;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.server.command.ServerCommandSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BoryaCommandsAndIdsTest {
    @TempDir
    Path tempDir;

    @Test
    void registeredCommandTreeContainsZeroUuidArgumentsOrParameters() {
        SharedConstants.createGameVersion();
        var dispatcher = new CommandDispatcher<ServerCommandSource>();
        BoryaCommands.register(dispatcher);

        var visited = new HashSet<CommandNode<ServerCommandSource>>();
        var queue = new ArrayDeque<CommandNode<ServerCommandSource>>();
        queue.add(dispatcher.getRoot());
        int nodeCount = 0;
        while (!queue.isEmpty()) {
            var node = queue.poll();
            if (!visited.add(node)) {
                continue;
            }
            nodeCount++;
            assertFalse(node.getName().toLowerCase().contains("uuid"),
                    "Command node name exposes uuid: " + node.getName());
            if (node instanceof ArgumentCommandNode<ServerCommandSource, ?> arg) {
                assertFalse(arg.getType() instanceof UuidArgumentType,
                        "Command node still uses UuidArgumentType: " + arg.getName());
            }
            queue.addAll(node.getChildren());
        }
        assertTrue(nodeCount > 25, "Expected populated command tree");

        // Quoted and unquoted Cyrillic / multi-word / ASCII companion IDs parse cleanly
        assertTrue(dispatcher.parse("boryan select \"Борянский хан3\"", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan select Борянский хан3", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan select Botya1", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan stop \"Борянский хан3\" off", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan rename \"Мурка2\" \"Новая Мурка\"", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan buy Botya1 combat", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan release \"Борянский хан3\" prepare abc123", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan remove \"Мурка2\" confirm abc123", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan transfer accept \"Борянский хан3\" tok123", null).getExceptions().isEmpty());
        assertTrue(dispatcher.parse("boryan transfer decline \"Борянский хан3\" tok123", null).getExceptions().isEmpty());
    }

    @Test
    void companionIdCommandFormattingUnwrappingAndUnicodeResolutionWork() {
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        var owner = UUID.randomUUID();
        var botya = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Botya");
        var murka = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Мурка");
        var khan = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Борянский хан");
        var quoted = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Кот \"Плут\"");

        assertEquals("Botya1", BoryaCompanionIds.formatForCommand("Botya1"));
        assertEquals("\"Мурка2\"", BoryaCompanionIds.formatForCommand("Мурка2"));
        assertEquals("\"Борянский хан3\"", BoryaCompanionIds.formatForCommand("Борянский хан3"));
        assertEquals("\"Кот \\\"Плут\\\"4\"", BoryaCompanionIds.formatForCommand("Кот \"Плут\"4"));

        assertEquals("Борянский хан3", BoryaCompanionIds.unwrapInput("\"Борянский хан3\""));
        assertEquals("Кот \"Плут\"4", BoryaCompanionIds.unwrapInput("\"Кот \\\"Плут\\\"4\""));
        assertEquals("Botya1", BoryaCompanionIds.unwrapInput("  Botya1  "));
        assertEquals("\"unterminated", BoryaCompanionIds.unwrapInput("\"unterminated"));

        assertEquals(Optional.of(botya.id()), BoryaCompanionIds.resolve(registry, "Botya1"));
        assertEquals(Optional.of(murka.id()), BoryaCompanionIds.resolve(registry, "\"Мурка2\""));
        assertEquals(Optional.of(khan.id()), BoryaCompanionIds.resolve(registry, "\"борянский   хан3\""));
        assertEquals(Optional.of(quoted.id()),
                BoryaCompanionIds.resolve(registry, BoryaCompanionIds.formatForCommand("Кот \"Плут\"4")));

        // Raw UUIDs and 8-char UUID tails never resolve
        assertTrue(BoryaCompanionIds.resolve(registry, botya.id().toString()).isEmpty());
        assertTrue(BoryaCompanionIds.resolve(registry, khan.id().toString().substring(28)).isEmpty());

        // Brigadier suggestions quote non-ASCII / space IDs automatically and match quoted prefix
        var allBuilder = new SuggestionsBuilder("/boryan select ", "/boryan select ".length());
        var allSuggestions = BoryaCompanionIds
                .suggestCandidates(registry, List.of(botya.id(), murka.id(), khan.id()), allBuilder).join()
                .getList().stream().map(com.mojang.brigadier.suggestion.Suggestion::getText).toList();
        assertEquals(List.of("\"Борянский хан3\"", "\"Мурка2\"", "Botya1"), allSuggestions);

        var quotedPrefix = new SuggestionsBuilder("/boryan select \"бор", "/boryan select ".length());
        var filtered = BoryaCompanionIds
                .suggestCandidates(registry, List.of(botya.id(), murka.id(), khan.id()), quotedPrefix).join()
                .getList().stream().map(com.mojang.brigadier.suggestion.Suggestion::getText).toList();
        assertEquals(List.of("\"Борянский хан3\""), filtered);

        // NFD -> NFC normalization via WorldState / Registry
        var composed = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "И\u0306ожик");
        assertEquals(Optional.of("Йожик5"), registry.modId(composed.id()));
        assertEquals(Optional.of(composed.id()), BoryaCompanionIds.resolve(registry, "И\u0306ожик5"));
    }

    @Test
    void worldStateV1MigrationIsAtomicDeterministicAndRetiresRemovedIdsAcrossSaves() throws IOException {
        SharedConstants.createGameVersion();
        UUID owner = UUID.randomUUID();
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        var c1 = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Botya");
        var c2 = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Борянский хан");
        assertTrue(registry.select(owner, c2.id()));
        var v2 = registry.snapshot();
        var v1 = new CompanionRegistry.Snapshot(1, v2.companions(), v2.selections(), false, v2.favorites(), null);

        var legacyNbt = new NbtCompound();
        legacyNbt.putByteArray("registry", CompanionSnapshotCodec.encode(v1));

        // First load triggers deterministic v1->v2 migration and marks state dirty
        var migrated = BoryaWorldState.read(legacyNbt, DynamicRegistryManager.EMPTY);
        assertTrue(migrated.registry().idsMigrated());
        assertTrue(migrated.isDirty());
        String expectedId1 = migrated.registry().modId(c1.id()).orElseThrow();
        String expectedId2 = migrated.registry().modId(c2.id()).orElseThrow();
        assertEquals(Optional.of(c2.id()), migrated.registry().selected(owner).map(CompanionCard::companionId));

        // Crash simulation before save: reloading original v1 NBT assigns identical IDs
        var crashReload = BoryaWorldState.read(legacyNbt, DynamicRegistryManager.EMPTY);
        assertEquals(expectedId1, crashReload.registry().modId(c1.id()).orElseThrow());
        assertEquals(expectedId2, crashReload.registry().modId(c2.id()).orElseThrow());

        // Persisting upgraded v2 clears migration flag on subsequent reloads
        var v2Nbt = migrated.writeNbt(new NbtCompound(), DynamicRegistryManager.EMPTY);
        var cleanReload = BoryaWorldState.read(v2Nbt, DynamicRegistryManager.EMPTY);
        assertFalse(cleanReload.registry().idsMigrated());
        assertFalse(cleanReload.isDirty());
        assertEquals(expectedId1, cleanReload.registry().modId(c1.id()).orElseThrow());
        assertEquals(expectedId2, cleanReload.registry().modId(c2.id()).orElseThrow());

        // Permanent removal retires the mod ID across disk save and reload
        var saveFile = tempDir.resolve("data/boryansk_companions.dat");
        assertTrue(cleanReload.removeCompanion(saveFile, cleanReload.registry().find(c1.id()).orElseThrow()).isPresent());
        var payload = NbtIo.readCompressed(saveFile, NbtSizeTracker.of(8 * 1024 * 1024)).getCompound("data");
        var afterRemoval = BoryaWorldState.read(payload, DynamicRegistryManager.EMPTY);
        assertTrue(afterRemoval.registry().resolve(expectedId1).isEmpty());
        assertTrue(afterRemoval.registry().snapshot().ids().retired().contains(expectedId1));
        var addedAfterRemoval = afterRemoval.registry().create(UUID.randomUUID(), owner, Optional.of(owner), "Botya");
        assertEquals(Optional.of("Botya3"), afterRemoval.registry().modId(addedAfterRemoval.id()));

        // Corrupted ledger fails closed instead of resetting counter
        var corrupt = v2Nbt.copy();
        var badSnapshot = new CompanionRegistry.Snapshot(2, v2.companions(), v2.selections(), false, v2.favorites(), null);
        corrupt.putByteArray("registry", CompanionSnapshotCodec.encode(badSnapshot));
        assertThrows(IllegalArgumentException.class,
                () -> BoryaWorldState.read(corrupt, DynamicRegistryManager.EMPTY));
    }

    @Test
    void playerNameNeverFallsBackToRawPlayerUuid() {
        var playerId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        String resolved = BoryaCompanionIds.playerName(null, playerId);
        assertFalse(resolved.contains("aaaaaaaa"));
        assertFalse(resolved.contains(playerId.toString()));
        assertEquals("unknown", resolved);
    }

    @Test
    void unwrapInputDoesNotExposeControlCharactersOrBreakStringArgumentParsing() {
        assertEquals("", BoryaCompanionIds.unwrapInput(null));
        assertEquals("\"\"", BoryaCompanionIds.formatForCommand(""));
        assertEquals("\"\"", BoryaCompanionIds.formatForCommand(null));
        // Confirm Brigadier string() type works seamlessly with formatted IDs
        var formattedList = new ArrayList<String>();
        formattedList.add(BoryaCompanionIds.formatForCommand("Botya1"));
        formattedList.add(BoryaCompanionIds.formatForCommand("Мурка2"));
        formattedList.add(BoryaCompanionIds.formatForCommand("Борянский хан3"));
        for (String arg : formattedList) {
            var reader = new com.mojang.brigadier.StringReader(arg);
            try {
                String parsed = StringArgumentType.string().parse(reader);
                assertFalse(reader.canRead());
                assertFalse(parsed.isEmpty());
            } catch (Exception e) {
                throw new AssertionError("Failed to parse formatted Brigadier argument: " + arg, e);
            }
        }
    }

    @Test
    void multiPlayerIsolationEscapedSuggestionsAndZeroDynamicUuidLeaks() {
        SharedConstants.createGameVersion();
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        UUID ownerA = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID ownerB = UUID.fromString("99999999-8888-7777-6666-555555555555");

        var a1 = registry.create(UUID.fromString("aaaa0001-0000-0000-0000-000000000001"), ownerA, Optional.of(ownerA),
                "Кот \"Плут\"");
        var b1 = registry.create(UUID.fromString("bbbb0002-0000-0000-0000-000000000002"), ownerB, Optional.of(ownerB),
                "Чужой Кот");
        assertTrue(registry.select(ownerA, a1.id()));

        // Escaped quote prefix matches quoted companion ID during Tab completion
        String prefix = BoryaCompanionIds.suggestionPrefix("\"Кот \\\"Пл");
        assertEquals("Кот \"Пл", prefix);
        assertEquals(List.of("Кот \"Плут\"1"), registry.suggestModIds(ownerA, CompanionCard.Filter.MINE, prefix, 10));

        // Non-operator A never receives foreign B companions in MINE suggestions or owned lookups
        assertEquals(List.of("Кот \"Плут\"1"), registry.suggestModIds(ownerA, CompanionCard.Filter.MINE, "", 10));
        assertFalse(registry.suggestModIds(ownerA, CompanionCard.Filter.MINE, "Чуж", 10).contains("Чужой Кот2"));
        assertTrue(BoryaSkillMenu.owned(registry, ownerA, b1.id()).isEmpty());
        assertTrue(BoryaSkillMenu.quickTarget(registry, ownerA, b1.id()).isEmpty());

        // Dynamic captions, HUD snapshots, profile views, and skill cards expose modId and zero UUID slices
        var hudCard = BoryaHud.snapshot(registry, ownerA, entity -> 100).orElseThrow();
        assertEquals("Кот \"Плут\"1", hudCard.modId());
        assertFalse(hudCard.modId().contains("aaaa0001"));

        var speaker = CompanionDialoguePackets.speakerLabel(a1.name(), hudCard.modId()).getString();
        assertFalse(speaker.contains("aaaa0001"));
        assertFalse(speaker.contains(a1.id().toString()));
        var caption = CompanionDialoguePackets.caption(a1.name(), hudCard.modId(), "Мяу").getString();
        assertFalse(caption.contains("aaaa0001"));

        // Cancelled transfer offer rejects accept even with previously issued offer UUID
        assertTrue(registry.offerTransfer(ownerA, a1.id(), ownerB, 10));
        UUID offerId = registry.pendingOffer(ownerB, a1.id(), 11).orElseThrow().id();
        assertTrue(registry.cancelTransfer(ownerA, a1.id(), 12));
        assertFalse(registry.acceptTransfer(ownerB, a1.id(), offerId, 13));
        assertEquals(Optional.of(ownerA), registry.find(a1.id()).orElseThrow().skills().ownerId());

        // Corrupt snapshots fail closed cleanly via BoryaWorldState
        var nbt = new net.minecraft.nbt.NbtCompound();
        nbt.putByteArray("registry", new byte[]{1, 2, 3});
        var corruptErr = assertThrows(IllegalArgumentException.class,
                () -> BoryaWorldState.read(nbt, DynamicRegistryManager.EMPTY));
        assertFalse(corruptErr.getMessage().contains("aaaa0001"));
    }
}
