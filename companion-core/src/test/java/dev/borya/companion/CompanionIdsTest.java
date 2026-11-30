package dev.borya.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

final class CompanionIdsTest {
    private static final Map<String, Integer> COSTS = Map.of("test:combat", 2);
    private static final CompanionLives.Policy POLICY = CompanionLives.Policy.nineLives(10);
    private static final String OVERWORLD = "minecraft:overworld";

    private static CompanionRegistry registry() {
        return new CompanionRegistry(COSTS, POLICY, 64);
    }

    private static Companion add(CompanionRegistry registry, String name) {
        return registry.create(UUID.randomUUID(), UUID.randomUUID(), Optional.empty(), name);
    }

    private static CompanionRegistry restart(CompanionRegistry registry) {
        var snapshot = CompanionSnapshotCodec.decode(CompanionSnapshotCodec.encode(registry.snapshot()));
        return CompanionRegistry.restore(COSTS, POLICY, 64, snapshot);
    }

    @Test
    void idIsFullOriginalNameFollowedByGlobalCreationNumber() {
        var registry = registry();
        var ids = List.of("Botya", "Мурка", "Борянский хан", "Botya").stream()
                .map(name -> registry.modId(add(registry, name).id()).orElseThrow()).toList();
        assertEquals(List.of("Botya1", "Мурка2", "Борянский хан3", "Botya4"), ids);
    }

    @Test
    void namesWithDigitsSpacesAndCyrillicAreKeptWhole() {
        var registry = registry();
        String digits = registry.modId(add(registry, "Бот 7").id()).orElseThrow();
        String emoji = registry.modId(add(registry, "Рыжик 🦊").id()).orElseThrow();
        assertEquals("Бот 71", digits);
        assertEquals("Рыжик 🦊2", emoji);
        assertEquals("Бот 7", registry.find(registry.resolve("Бот 71").orElseThrow()).orElseThrow().name());
    }

    @Test
    void innerWhitespaceIsCollapsedSoTheIdCanAlwaysBeTyped() {
        var registry = registry();
        assertEquals("Борянский хан1", registry.modId(add(registry, "  Борянский \u00A0 хан ").id()).orElseThrow());
    }

    @Test
    void resolverIgnoresCaseSpacingAndUnicodeCompositionButNothingElse() {
        var registry = registry();
        var khan = add(registry, "Борянский хан");
        assertEquals(Optional.of(khan.id()), registry.resolve("Борянский хан1"));
        assertEquals(Optional.of(khan.id()), registry.resolve("  борянский   ХАН1 "));
        assertEquals(Optional.empty(), registry.resolve("Борянский хан"));
        assertEquals(Optional.empty(), registry.resolve("Борянский хан2"));
        assertEquals(Optional.empty(), registry.resolve(""));
        assertEquals(Optional.empty(), registry.resolve(null));
        assertEquals(Optional.empty(), registry.resolve("x".repeat(500)));
        var composed = registry.modId(add(registry, "Йо\u0301ж").id()).orElseThrow();
        assertEquals(composed, Normalizer.normalize(composed, Normalizer.Form.NFC));
        assertTrue(registry.resolve("Йо\u0301ж2").isPresent());
    }

    @Test
    void aRawUuidNeverResolvesAndNicknamesAndNamesAreNotKeys() {
        var registry = registry();
        var botya = add(registry, "Botya");
        assertEquals(Optional.empty(), registry.resolve(botya.id().toString()));
        assertEquals(Optional.empty(), registry.resolve("Botya"));
        assertFalse(registry.rename(UUID.randomUUID(), botya.id(), "Другое"));
        assertEquals(Optional.of("Botya1"), registry.modId(botya.id()));
    }

    @Test
    void suggestionsAreSortedPrefixBasedAndScopedToTheVisibleSet() {
        var registry = registry();
        var viewer = UUID.randomUUID();
        var own = registry.create(UUID.randomUUID(), UUID.randomUUID(), Optional.of(viewer), "Борянский хан");
        add(registry, "Борис");
        add(registry, "Botya");
        assertEquals(List.of("Борис2", "Борянский хан1"),
                registry.suggestModIds(viewer, CompanionCard.Filter.ALL, "бор", 10));
        assertEquals(List.of("Борянский хан1"), registry.suggestModIds(viewer, CompanionCard.Filter.MINE, "", 10));
        assertEquals(List.of("Борис2"), registry.suggestModIds(viewer, CompanionCard.Filter.ALL, "бор", 1));
        assertEquals(List.of(), registry.suggestModIds(viewer, CompanionCard.Filter.ALL, own.id().toString(), 10));
    }

    @Test
    void searchMatchesTheModIdAndNeverTheUuid() {
        var registry = registry();
        var viewer = UUID.randomUUID();
        var botya = add(registry, "Botya");
        add(registry, "Мурка");
        assertEquals(List.of("Botya1"), registry.list(viewer, CompanionCard.Filter.ALL, "tya1", 0, 10).stream()
                .map(CompanionCard::modId).toList());
        String uuidPart = botya.id().toString().substring(0, 8);
        assertEquals(List.of(), registry.list(viewer, CompanionCard.Filter.ALL, uuidPart, 0, 10));
    }

    @Test
    void concatenationCollisionsSkipAheadInsteadOfDuplicating() {
        var ids = new CompanionIds();
        assertEquals("x1", ids.issue(UUID.randomUUID(), "x"));
        assertEquals("Botya12", ids.issue(UUID.randomUUID(), "Botya1"));
        for (int i = 3; i <= 11; i++) {
            ids.issue(UUID.randomUUID(), "f");
        }
        var clash = UUID.randomUUID();
        String id = ids.issue(clash, "Botya");
        assertEquals("Botya13", id);
        assertEquals(13, ids.state().lastIssued());
        assertEquals(Optional.of(clash), ids.resolve("botya13"));
    }

    @Test
    void caseOnlyDifferencesCannotProduceTheSameIdEither() {
        var ids = new CompanionIds();
        ids.issue(UUID.randomUUID(), "A");
        ids.issue(UUID.randomUUID(), "A1");
        for (int i = 3; i <= 11; i++) {
            ids.issue(UUID.randomUUID(), "z");
        }
        assertEquals("a13", ids.issue(UUID.randomUUID(), "a"));
    }

    @Test
    void retiredIdsAreNeverHandedOutAgain() {
        var ids = new CompanionIds();
        ids.issue(UUID.randomUUID(), "x");
        var gone = UUID.randomUUID();
        assertEquals("Botya12", ids.issue(gone, "Botya1"));
        ids.retire(gone);
        assertEquals(Optional.empty(), ids.resolve("Botya12"));
        assertTrue(ids.isReserved("Botya12"));
        for (int i = 3; i <= 11; i++) {
            ids.issue(UUID.randomUUID(), "f");
        }
        assertEquals("Botya13", ids.issue(UUID.randomUUID(), "Botya"));
    }

    @Test
    void removedCompanionsKeepTheirNumberReservedAcrossRestarts() {
        var registry = registry();
        var first = add(registry, "Botya");
        var skills = registry.find(first.id()).orElseThrow().skills();
        assertTrue(registry.removeCompanion(first.id(), skills));
        var second = add(registry, "Botya");
        assertEquals(Optional.of("Botya2"), registry.modId(second.id()));
        var restored = restart(registry);
        assertEquals(Optional.empty(), restored.resolve("Botya1"));
        assertEquals(Optional.of("Botya3"), restored.modId(add(restored, "Botya").id()));
    }

    @Test
    void parallelCreationYieldsDistinctIdsAndAGaplessCounter() throws Exception {
        var registry = new CompanionRegistry(COSTS, POLICY, 1_000);
        var pool = Executors.newFixedThreadPool(8);
        var futures = new ArrayList<Future<String>>();
        for (int i = 0; i < 400; i++) {
            futures.add(pool.submit(() -> registry.modId(add(registry, "Botya").id()).orElseThrow()));
        }
        var seen = new HashSet<String>();
        for (var future : futures) {
            assertTrue(seen.add(future.get()));
        }
        pool.shutdown();
        assertEquals(400, seen.size());
        assertEquals(400, registry.snapshot().ids().lastIssued());
    }

    @Test
    void failedCreationNeverLeavesADanglingOrReusableId() {
        var registry = registry();
        var id = UUID.randomUUID();
        var entity = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        registry.createBound(id, UUID.randomUUID(), Optional.empty(), "Botya", entity);
        assertThrows(IllegalArgumentException.class,
                () -> registry.create(id, UUID.randomUUID(), Optional.empty(), "Другой"));
        assertThrows(IllegalArgumentException.class,
                () -> registry.createBound(UUID.randomUUID(), UUID.randomUUID(), Optional.empty(), "Третий", entity));
        assertEquals(1, registry.snapshot().ids().lastIssued());
        assertEquals(Optional.of("Другой2"), registry.modId(add(registry, "Другой").id()));
    }

    @Test
    void counterExhaustionFailsClosed() {
        var near = CompanionIds.restore(new CompanionIds.State(Long.MAX_VALUE, Map.of(), List.of()));
        assertThrows(IllegalStateException.class, () -> near.issue(UUID.randomUUID(), "Botya"));
    }

    @Test
    void idSurvivesRenameDeathRevivalTransferReleaseAndRestart() {
        var registry = registry();
        var alice = UUID.randomUUID();
        var bob = UUID.randomUUID();
        var botya = registry.createBound(UUID.randomUUID(), alice, Optional.of(alice), "Botya",
                new Companion.Entity(UUID.randomUUID(), OVERWORLD));
        UUID id = botya.id();
        String modId = registry.modId(id).orElseThrow();
        assertEquals("Botya1", modId);

        assertTrue(registry.rename(alice, id, "Совсем другое имя"));
        assertEquals(Optional.of(modId), registry.modId(id));
        assertEquals(Optional.empty(), registry.resolve("Совсем другое имя1"));

        var body = registry.find(id).orElseThrow().entity().orElseThrow();
        assertTrue(registry.recordDeath(id, new CompanionLives.Death(body.entityId(), "test:fall", 100)));
        assertEquals(Optional.of(id), registry.resolve(modId));
        var replacement = new Companion.Entity(UUID.randomUUID(), OVERWORLD);
        assertTrue(registry.recordRevival(id, replacement, CompanionLives.Trigger.AUTOMATIC, 110));
        assertEquals(Optional.of(id), registry.resolve(modId));

        assertTrue(registry.offerTransfer(alice, id, bob, 200));
        assertTrue(registry.acceptOwnership(bob, id, 210));
        assertEquals(Optional.of(modId), registry.modId(id));
        var state = registry.find(id).orElseThrow().skills();
        assertTrue(registry.releaseOwnership(bob, id, state));
        assertEquals(Optional.of(modId), registry.modId(id));

        var restored = restart(registry);
        assertEquals(Optional.of(modId), restored.modId(id));
        assertEquals(Optional.of(id), restored.resolve(modId));
        assertEquals(registry.snapshot(), restored.snapshot());
    }

    @Test
    void adoptedChildrenGetTheirOwnIdFromTheSameCounter() {
        var registry = registry();
        add(registry, "Botya");
        var child = registry.createChild(UUID.randomUUID(), UUID.randomUUID(), "Малыш", CompanionProfile.defaults());
        assertEquals(Optional.of("Малыш2"), registry.modId(child.id()));
    }

    @Test
    void cardsExposeTheModIdAndInvitationsMapToIt() {
        var registry = registry();
        var alice = UUID.randomUUID();
        var bob = UUID.randomUUID();
        var c = registry.create(UUID.randomUUID(), alice, Optional.of(alice), "Мурка");
        var card = registry.list(alice, CompanionCard.Filter.MINE, "", 0, 10).getFirst();
        assertEquals("Мурка1", card.modId());
        assertTrue(registry.offerTransfer(alice, c.id(), bob, 5));
        assertEquals(Optional.of("Мурка1"),
                registry.modId(registry.incomingTransfers(bob, 6, 0, 10).getFirst().companionId()));
    }

    @Test
    void snapshotCarriesTheLedgerAndRoundTripsExactly() {
        var registry = registry();
        add(registry, "Botya");
        add(registry, "Мурка");
        var state = registry.snapshot().ids();
        assertEquals(2, state.lastIssued());
        assertEquals(Set.copyOf(List.of("Botya1", "Мурка2")), Set.copyOf(state.ids().values()));
        assertEquals(registry.snapshot(), restart(registry).snapshot());
    }

    @Test
    void legacyVersionOneSavesAreMigratedOnceDeterministicallyAndPreservesSelections() {
        var source = registry();
        var owner = UUID.randomUUID();
        var a = source.create(UUID.randomUUID(), owner, Optional.of(owner), "Botya");
        var b = source.create(UUID.randomUUID(), owner, Optional.of(owner), "Мурка");
        var c = source.create(UUID.randomUUID(), owner, Optional.of(owner), "Botya");
        assertTrue(source.select(owner, b.id()));
        var v2 = source.snapshot();
        var v1 = new CompanionRegistry.Snapshot(1, v2.companions(), v2.selections(), v2.legacySkillsImported(),
                v2.favorites(), null);
        byte[] legacyBytes = CompanionSnapshotCodec.encode(v1);

        var migrated = CompanionRegistry.restore(COSTS, POLICY, 64, CompanionSnapshotCodec.decode(legacyBytes));
        assertTrue(migrated.idsMigrated());
        assertEquals(b.id(), migrated.selection(owner).orElseThrow().companionId());
        assertTrue(migrated.selected(owner).orElseThrow().selected());
        var sortedByUuid = List.of(a, b, c).stream().sorted(Comparator.comparing(Companion::id)).toList();
        for (int i = 0; i < sortedByUuid.size(); i++) {
            var companion = sortedByUuid.get(i);
            assertEquals(companion.name() + (i + 1), migrated.modId(companion.id()).orElseThrow());
        }
        var again = CompanionRegistry.restore(COSTS, POLICY, 64, CompanionSnapshotCodec.decode(legacyBytes));
        assertEquals(migrated.snapshot().ids(), again.snapshot().ids());
        var saved = restart(migrated);
        assertFalse(saved.idsMigrated());
        assertEquals(migrated.snapshot().ids(), saved.snapshot().ids());
        assertEquals(Optional.of("Botya4"), saved.modId(add(saved, "Botya").id()));
    }

    @Test
    void legacyJsonWithoutAnIdsFieldStillDecodes() {
        var source = registry();
        add(source, "Botya");
        String json = new String(CompanionSnapshotCodec.encode(new CompanionRegistry.Snapshot(1,
                source.snapshot().companions(), Map.of(), false, Map.of(), null)), StandardCharsets.UTF_8);
        String withoutIds = json.replace(",\"ids\":null", "");
        assertNotEquals(json, withoutIds);
        var restored = CompanionRegistry.restore(COSTS, POLICY, 64,
                CompanionSnapshotCodec.decode(withoutIds.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, restored.size());
        assertTrue(restored.modId(restored.snapshot().companions().getFirst().id()).isPresent());
    }

    @Test
    void emptyLegacyWorldMigratesWithoutFlagging() {
        var legacy = new CompanionRegistry.Snapshot(1, List.of(), Map.of(), false, Map.of(), null);
        var restored = CompanionRegistry.restore(COSTS, POLICY, 64, legacy);
        assertFalse(restored.idsMigrated());
        assertEquals(Optional.of("Botya1"), restored.modId(add(restored, "Botya").id()));
    }

    @Test
    void corruptLedgersAreRejectedInsteadOfRiskingReuse() {
        var registry = registry();
        var a = add(registry, "Botya");
        add(registry, "Мурка");
        var good = registry.snapshot();
        var ids = good.ids();

        Map<UUID, String> same = new HashMap<>(ids.ids());
        same.replaceAll((id, value) -> "Botya1");
        assertRejected(good, new CompanionIds.State(2, same, List.of()));
        assertRejected(good, new CompanionIds.State(1, ids.ids(), List.of()));
        assertRejected(good, new CompanionIds.State(0, ids.ids(), List.of()));
        assertRejected(good, new CompanionIds.State(2, Map.of(a.id(), ids.ids().get(a.id())), List.of()));
        assertRejected(good, new CompanionIds.State(2, ids.ids(), List.of("Botya1")));
        assertRejected(good, new CompanionIds.State(2, withId(ids, a.id(), "Botya"), List.of()));
        assertRejected(good, new CompanionIds.State(2, withId(ids, a.id(), "Bo\ntya1"), List.of()));
        assertRejected(good, new CompanionIds.State(2, withId(ids, a.id(), "Botya00"), List.of()));
        assertRejected(good, new CompanionIds.State(2, withId(ids, a.id(), "A 2"), List.of())); // space before number
        assertRejected(good, new CompanionIds.State(2, withId(ids, a.id(), "x".repeat(65) + "1"), List.of())); // base > 64
        var noLedger = new CompanionRegistry.Snapshot(2, good.companions(), good.selections(), false, good.favorites(), null);
        assertThrows(IllegalArgumentException.class, () -> CompanionRegistry.restore(COSTS, POLICY, 64, noLedger));
        var legacyWithLedger = new CompanionRegistry.Snapshot(1, good.companions(), good.selections(), false,
                good.favorites(), ids);
        assertThrows(IllegalArgumentException.class, () -> CompanionRegistry.restore(COSTS, POLICY, 64, legacyWithLedger));
    }

    @Test
    void handlesLargeCompanionRosterSearchAndSuggestions() {
        var registry = new CompanionRegistry(COSTS, POLICY, 2_000);
        var owner = UUID.randomUUID();
        for (int i = 0; i < 1_000; i++) {
            String name = i % 3 == 0 ? "Борянский хан" : i % 3 == 1 ? "Мурка" : "Botya";
            registry.create(UUID.randomUUID(), owner, Optional.of(owner), name);
        }
        var target = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Особый Кот");
        String expectedId = registry.modId(target.id()).orElseThrow();
        assertEquals("Особый Кот1001", expectedId);
        assertEquals(Optional.of(target.id()), registry.resolve("особый   кот1001"));
        assertEquals(List.of("Особый Кот1001"),
                registry.list(owner, CompanionCard.Filter.MINE, "кот1001", 0, 10).stream()
                        .map(CompanionCard::modId).toList());
        assertEquals(List.of("Особый Кот1001"),
                registry.suggestModIds(owner, CompanionCard.Filter.MINE, "особый", 10));
    }

    private static Map<UUID, String> withId(CompanionIds.State state, UUID id, String value) {
        var copy = new HashMap<>(state.ids());
        copy.put(id, value);
        return copy;
    }

    private static void assertRejected(CompanionRegistry.Snapshot good, CompanionIds.State ids) {
        var bad = new CompanionRegistry.Snapshot(2, good.companions(), good.selections(), false, good.favorites(), ids);
        assertThrows(IllegalArgumentException.class, () -> CompanionRegistry.restore(COSTS, POLICY, 64, bad));
    }

    @Test
    void uuidsNeverAppearInTheUserFacingStrings() {
        var registry = registry();
        var c = add(registry, "Botya");
        var card = registry.list(UUID.randomUUID(), CompanionCard.Filter.ALL, "", 0, 10).getFirst();
        assertFalse(card.modId().contains(c.id().toString().substring(0, 8)));
        assertFalse(registry.suggestModIds(UUID.randomUUID(), CompanionCard.Filter.ALL, "", 10).toString()
                .contains(c.id().toString().substring(0, 8)));
    }

    @Test
    void handlesScaleOfFiveThousandCompanionsAndUnicodeEquivalence() {
        var registry = new CompanionRegistry(COSTS, POLICY, 10_000);
        var owner = UUID.randomUUID();
        for (int i = 0; i < 4_999; i++) {
            String name = switch (i % 4) {
                case 0 -> "Борянский хан";
                case 1 -> "Мурка";
                case 2 -> "Botya";
                default -> "Рыжик9";
            };
            registry.create(UUID.randomUUID(), owner, Optional.of(owner), name);
        }
        var decomposed = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "И\u0306осиф Кот");
        assertEquals(Optional.of("Йосиф Кот5000"), registry.modId(decomposed.id()));
        assertEquals(Optional.of(decomposed.id()), registry.resolve("И\u0306осиф   кот5000"));
        assertEquals(Optional.of(decomposed.id()), registry.resolve("йосиф кот5000"));

        var restored = restart(registry);
        assertEquals(5_000, restored.snapshot().ids().lastIssued());
        assertEquals(Optional.of("Йосиф Кот5000"), restored.modId(decomposed.id()));
    }

    @Test
    void invisibleFormatSpoofingCharsAreBlockedAndExceptionsHideUuids() {
        var registry = registry();
        var owner = UUID.randomUUID();
        UUID id = UUID.fromString("aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb");
        var botya = registry.create(id, owner, Optional.of(owner), "Botya");

        for (String spoofed : List.of("Botya\u200B", "\uFEFFBotya", "Botya\u202E", "Bo\u00ADtya")) {
            assertThrows(IllegalArgumentException.class,
                    () -> registry.create(UUID.randomUUID(), owner, Optional.of(owner), spoofed));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, botya.id(), spoofed));
        }

        // Compound emoji with ZWJ / variation selector remains valid
        var emoji = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Котик ❤️");
        assertEquals("Котик ❤️2", registry.modId(emoji.id()).orElseThrow());

        // Copy-pasted invisible BOM/ZWSP in resolve input still collapses to the canonical mod ID
        assertEquals(Optional.of(botya.id()), registry.resolve("\uFEFFBotya\u200B1"));

        // Corrupt ledger containing invisible format char is rejected
        var good = registry.snapshot();
        assertRejected(good, new CompanionIds.State(2,
                Map.of(botya.id(), "Botya\u200B1", emoji.id(), "Котик ❤️2"), List.of()));

        // Core registry exceptions never expose raw companion UUID strings
        var duplicate = assertThrows(IllegalArgumentException.class,
                () -> registry.create(id, owner, Optional.of(owner), "Other"));
        assertFalse(duplicate.getMessage().contains("aaaaaaaa"));
        assertFalse(duplicate.getMessage().contains(id.toString()));

        var badSelection = new CompanionRegistry.Snapshot(2, good.companions(),
                Map.of(owner, UUID.fromString("cccccccc-dddd-eeee-ffff-111111111111")),
                false, Map.of(), good.ids());
        var selErr = assertThrows(IllegalArgumentException.class,
                () -> CompanionRegistry.restore(COSTS, POLICY, 64, badSelection));
        assertFalse(selErr.getMessage().contains("cccccccc"));
    }
}
