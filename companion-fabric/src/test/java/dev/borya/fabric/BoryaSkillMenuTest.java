package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionCard.DimensionFilter;
import dev.borya.companion.CompanionCard.LifeFilter;
import dev.borya.companion.CompanionCard.NameOrder;
import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionLives.Mode;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionMenuPackets;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.Card;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogScope;
import dev.borya.fabric.network.CompanionMenuPackets.DimensionScope;
import dev.borya.fabric.network.CompanionMenuPackets.FavoriteRequest;
import dev.borya.fabric.network.CompanionMenuPackets.FilteredCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogReply;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.QuickAction;
import dev.borya.fabric.network.CompanionMenuPackets.QuickActionRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Result;
import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import dev.borya.fabric.network.CompanionWheelPackets.Open;
import dev.borya.fabric.network.CompanionWheelPackets.Snapshot;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

final class BoryaSkillMenuTest {
    private static final Map<String, Integer> COSTS = Map.of("combat", 1, "mining", 1);

    private final CompanionRegistry registry = new CompanionRegistry(COSTS, CompanionLives.Policy.nineLives(200), 16);
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void publicCatalogShowsForeignAndUnownedCardsWithNoPrivateDetailsOrSelectionChange() {
        var own = create(id(1), owner);
        var foreign = create(id(2), other);
        var unowned = registry.create(id(3), other, Optional.empty(), "Боря").id();
        registry.grantPoints(foreign, 3);
        send(owner, 0, Action.SELECT, own, null);
        var before = registry.snapshot();

        var request = new PublicCatalogRequest(id(10), 0, "бОР", LifeFilter.ALIVE, CatalogScope.ALL,
                NameOrder.ASCENDING);
        var reply = BoryaSkillMenu.publicCatalog(registry, owner, request);
        assertEquals(request.ticket(), reply.ticket());
        assertEquals(Result.VIEWED, reply.result());
        var view = reply.view().orElseThrow();
        assertEquals(List.of(own, foreign, unowned), view.cards().stream().map(Card::id).toList());
        assertTrue(view.selected().isEmpty());
        assertEquals(before, registry.snapshot());

        assertEquals(Result.NO_ACCESS, send(owner, 0, Action.SELECT, foreign, null).result());
        assertEquals(Result.NO_ACCESS, send(owner, 0, Action.BUY, foreign, "combat").result());
        assertEquals(before, registry.snapshot());
    }

    @Test
    void favoriteRequestsArePrivateIdempotentAndDistinctFromOwnership() {
        var foreign = create(id(1), other);
        create(id(2), owner);
        var marked = new PublicCatalogRequest(id(10), 0, "бор", LifeFilter.ALIVE, CatalogScope.ALL,
                NameOrder.ASCENDING, true);
        var request = new FavoriteRequest(marked, foreign, true);
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            FavoriteRequest.CODEC.encode(buffer, request);
            var decoded = FavoriteRequest.CODEC.decode(buffer);
            assertEquals(request, decoded);
            assertFalse(buffer.isReadable());

            var reply = BoryaSkillMenu.changeFavorite(registry, owner, decoded);
            assertEquals(Result.FAVORITE_UPDATED, reply.result());
            assertEquals(List.of(foreign), reply.view().orElseThrow().cards().stream().map(Card::id).toList());
            assertEquals(Result.VIEWED, BoryaSkillMenu.changeFavorite(registry, owner, decoded).result());
            assertEquals(Result.NO_ACCESS, send(owner, 0, Action.BUY, foreign, "combat").result());

            var catalogReply = BoryaSkillMenu.catalogReply(registry, owner, reply);
            assertEquals(Set.of(foreign), catalogReply.favorites());
            buffer.clear();
            PublicCatalogReply.CODEC.encode(buffer, catalogReply);
            assertEquals(catalogReply, PublicCatalogReply.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            buffer.clear();
            PublicCatalogReply.CODEC.encode(buffer, catalogReply);
            buffer.setByte(buffer.writerIndex() - 1, 1 << CompanionMenuPackets.PAGE_SIZE);
            assertThrows(DecoderException.class, () -> PublicCatalogReply.CODEC.decode(buffer));

            var guestView = BoryaSkillMenu.publicCatalog(registry, other, marked).view().orElseThrow();
            assertTrue(guestView.cards().isEmpty());
            var all = new PublicCatalogRequest(id(11), 0, "", LifeFilter.ALL, CatalogScope.ALL, NameOrder.ASCENDING);
            var guestReply = BoryaSkillMenu.catalogReply(registry, other, BoryaSkillMenu.publicCatalog(registry, other, all));
            assertTrue(guestReply.favorites().isEmpty());

            var removed = BoryaSkillMenu.changeFavorite(registry, owner, new FavoriteRequest(marked, foreign, false));
            assertEquals(Result.FAVORITE_UPDATED, removed.result());
            assertTrue(removed.view().orElseThrow().cards().isEmpty());
            assertTrue(registry.favorites(owner).isEmpty());
        } finally {
            buffer.release();
        }
    }

    @Test
    void favoriteLimitLeavesExistingMarksAndAllowsReplacement() {
        for (int number = 1; number <= CompanionRegistry.MAX_FAVORITES; number++) {
            var target = registry.create(id(number), owner, Optional.empty(), "Боря");
            assertEquals(CompanionRegistry.FavoriteResult.UPDATED, registry.setFavorite(owner, target.id(), true));
        }
        var extra = registry.create(id(CompanionRegistry.MAX_FAVORITES + 1), owner, Optional.empty(), "Боря");
        var catalog = new PublicCatalogRequest(id(100), 0, "", LifeFilter.ALL, CatalogScope.ALL, NameOrder.ASCENDING);
        var request = new FavoriteRequest(catalog, extra.id(), true);
        var before = registry.favorites(owner);
        assertEquals(Result.FAVORITE_LIMIT, BoryaSkillMenu.changeFavorite(registry, owner, request).result());
        assertEquals(before, registry.favorites(owner));
        assertEquals(Result.FAVORITE_UPDATED, BoryaSkillMenu.changeFavorite(registry, other, request).result());
        assertEquals(Result.FAVORITE_UPDATED,
                BoryaSkillMenu.changeFavorite(registry, owner, new FavoriteRequest(catalog, id(1), false)).result());
        assertEquals(Result.FAVORITE_UPDATED, BoryaSkillMenu.changeFavorite(registry, owner, request).result());
    }

    @Test
    void unownedCatalogUsesCurrentOwnershipTogetherWithStatusAndSearch() {
        var owned = create(id(1), owner);
        create(id(2), other);
        var unowned = registry.create(id(3), other, Optional.empty(), "Боря").id();
        registry.create(id(4), other, Optional.empty(), "Искра");
        var archived = afterDeath(5, owner, Mode.FINAL);
        assertTrue(registry.releaseOwnership(owner, archived, registry.find(archived).orElseThrow().skills()));

        var request = new PublicCatalogRequest(id(10), 0, "бОР", LifeFilter.ALIVE, CatalogScope.UNOWNED,
                NameOrder.ASCENDING);
        var first = BoryaSkillMenu.publicCatalog(registry, owner, request).view().orElseThrow();
        assertEquals(List.of(unowned), first.cards().stream().map(Card::id).toList());

        assertTrue(registry.releaseOwnership(owner, owned, registry.find(owned).orElseThrow().skills()));
        var refreshed = BoryaSkillMenu.publicCatalog(registry, other, request).view().orElseThrow();
        assertEquals(List.of(owned, unowned), refreshed.cards().stream().map(Card::id).toList());
        assertTrue(refreshed.selected().isEmpty());
    }

    @Test
    void catalogSortsMatchingNamesBeforePagingAndKeepsUuidTiesInBothDirections() {
        registry.create(id(1), owner, Optional.empty(), "Луна Г");
        registry.create(id(2), owner, Optional.empty(), "луна а");
        registry.create(id(3), owner, Optional.empty(), "Луна Б");
        registry.create(id(4), owner, Optional.empty(), "Луна В");
        registry.create(id(5), owner, Optional.empty(), "Луна А");
        registry.create(id(6), owner, Optional.empty(), "Луна 0");
        registry.create(id(7), owner, Optional.of(other), "Луна Д");
        registry.create(id(8), owner, Optional.empty(), "Мира");

        var ascending = new PublicCatalogRequest(id(10), 0, "луна", LifeFilter.ALIVE, CatalogScope.UNOWNED,
                NameOrder.ASCENDING);
        var firstAscending = BoryaSkillMenu.publicCatalog(registry, owner, ascending).view().orElseThrow();
        assertTrue(firstAscending.hasNext());
        assertEquals(List.of(id(6), id(2), id(5), id(3)), firstAscending.cards().stream().map(Card::id).toList());

        var descending = new PublicCatalogRequest(id(11), 0, "луна", LifeFilter.ALIVE, CatalogScope.UNOWNED,
                NameOrder.DESCENDING);
        var firstDescending = BoryaSkillMenu.publicCatalog(registry, owner, descending).view().orElseThrow();
        assertTrue(firstDescending.hasNext());
        assertEquals(List.of(id(1), id(4), id(3), id(2)), firstDescending.cards().stream().map(Card::id).toList());

        var second = new PublicCatalogRequest(id(12), 1, "луна", LifeFilter.ALIVE, CatalogScope.UNOWNED,
                NameOrder.DESCENDING);
        var secondDescending = BoryaSkillMenu.publicCatalog(registry, owner, second).view().orElseThrow();
        assertFalse(secondDescending.hasNext());
        assertEquals(List.of(id(5), id(6)), secondDescending.cards().stream().map(Card::id).toList());
    }

    @Test
    void publicCatalogCanPagePastThePersonalLimitAndRoundTripItsReply() {
        int firstBeyondPersonalPages = (CompanionMenuPackets.MAX_PAGE + 1) * CompanionMenuPackets.PAGE_SIZE + 1;
        for (int number = 1; number <= firstBeyondPersonalPages; number++) {
            registry.create(id(number), owner, Optional.empty(), "Боря");
        }

        var boundary = new PublicCatalogRequest(id(10), CompanionMenuPackets.MAX_PAGE, "", LifeFilter.ALL,
                CatalogScope.ALL, NameOrder.ASCENDING);
        assertTrue(BoryaSkillMenu.publicCatalog(registry, owner, boundary).view().orElseThrow().hasNext());

        var request = new PublicCatalogRequest(id(11), CompanionMenuPackets.MAX_PAGE + 1, "бор", LifeFilter.ALIVE,
                CatalogScope.UNOWNED, NameOrder.DESCENDING);
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            PublicCatalogRequest.CODEC.encode(buffer, request);
            var decoded = PublicCatalogRequest.CODEC.decode(buffer);
            assertEquals(request, decoded);
            assertFalse(buffer.isReadable());

            var reply = BoryaSkillMenu.publicCatalog(registry, owner, decoded);
            var view = reply.view().orElseThrow();
            assertFalse(view.hasNext());
            assertEquals(List.of(id(firstBeyondPersonalPages)), view.cards().stream().map(Card::id).toList());
            buffer.clear();
            Reply.CODEC.encode(buffer, reply);
            assertEquals(reply, Reply.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            buffer.clear();
            buffer.writeUuid(request.ticket());
            buffer.writeVarInt(CompanionMenuPackets.MAX_PUBLIC_PAGE + 1);
            assertThrows(DecoderException.class, () -> PublicCatalogRequest.CODEC.decode(buffer));

            buffer.clear();
            PublicCatalogRequest.CODEC.encode(buffer, request);
            buffer.setByte(buffer.writerIndex() - 3, CatalogScope.values().length);
            assertThrows(DecoderException.class, () -> PublicCatalogRequest.CODEC.decode(buffer));

            buffer.clear();
            PublicCatalogRequest.CODEC.encode(buffer, request);
            buffer.setByte(buffer.writerIndex() - 2, NameOrder.values().length);
            assertThrows(DecoderException.class, () -> PublicCatalogRequest.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void pagesOnlyRevealOwnedCardsAndHideAStaleForeignSelection() {
        for (int number = 1; number <= 5; number++) {
            create(id(number), owner);
        }
        var foreign = create(id(6), other);
        assertTrue(registry.select(owner, foreign));

        var first = send(owner, 0, Action.VIEW, null, null).view().orElseThrow();
        assertEquals(List.of(id(1), id(2), id(3), id(4)), first.cards().stream().map(Card::id).toList());
        assertTrue(first.hasNext());
        assertTrue(first.selected().isEmpty());

        var next = send(owner, 1, Action.VIEW, null, null).view().orElseThrow();
        assertEquals(List.of(id(5)), next.cards().stream().map(Card::id).toList());
        assertFalse(next.hasNext());
        var denied = send(owner, 1, Action.SELECT, foreign, null);
        assertEquals(Result.NO_ACCESS, denied.result());
        assertTrue(denied.view().orElseThrow().selected().isEmpty());
    }

    @Test
    void searchesOwnedCardsBeforePagingAndKeepsSelectionById() {
        for (int number = 1; number <= 5; number++) {
            create(id(number), owner);
        }
        var foreign = create(id(6), other);
        var selected = registry.create(id(8), owner, Optional.of(owner), "Искра").id();
        send(owner, 0, Action.SELECT, selected, null);

        var first = send(owner, 0, " бОР ", Action.VIEW, null, null).view().orElseThrow();
        assertEquals(List.of(id(1), id(2), id(3), id(4)), first.cards().stream().map(Card::id).toList());
        assertTrue(first.hasNext());
        assertEquals(selected, first.selected().orElseThrow().card().id());

        var next = send(owner, 1, "бор", Action.VIEW, null, null).view().orElseThrow();
        assertEquals(List.of(id(5)), next.cards().stream().map(Card::id).toList());
        assertFalse(next.hasNext());

        var matchId = registry.modId(id(5)).orElseThrow();
        var match = send(owner, 0, matchId, Action.SELECT, id(5), null);
        assertEquals(Result.SELECTED, match.result());
        var matchView = match.view().orElseThrow();
        assertEquals(List.of(id(5)), matchView.cards().stream().map(Card::id).toList());
        assertEquals(id(5), matchView.selected().orElseThrow().card().id());
        assertTrue(send(owner, 0, "000000000005", Action.VIEW, null, null).view().orElseThrow().cards().isEmpty());

        var denied = send(owner, 0, registry.modId(foreign).orElseThrow(), Action.SELECT, foreign, null);
        assertEquals(Result.NO_ACCESS, denied.result());
        assertTrue(denied.view().orElseThrow().cards().isEmpty());
    }

    @Test
    void lifeFilterCombinesWithSearchAndOwnerBeforePaging() {
        var alive = create(id(1), owner);
        var reviving = afterDeath(2, owner, Mode.UNLIMITED);
        var item = afterDeath(3, owner, Mode.ITEM);
        var admin = afterDeath(4, owner, Mode.ADMIN);
        var archived = afterDeath(5, owner, Mode.FINAL);
        var foreign = afterDeath(6, other, Mode.ITEM);
        var alsoReviving = afterDeath(7, owner, Mode.UNLIMITED);
        var alsoWaiting = afterDeath(8, owner, Mode.ADMIN);
        send(owner, 0, Action.SELECT, alive, null);

        var first = filteredView(0, "бОР", LifeFilter.REVIVING);
        assertEquals(List.of(reviving, item, admin, alsoReviving), first.cards().stream().map(Card::id).toList());
        assertTrue(first.hasNext());
        assertEquals(alive, first.selected().orElseThrow().card().id());
        var next = filteredView(1, "бор", LifeFilter.REVIVING);
        assertEquals(List.of(alsoWaiting), next.cards().stream().map(Card::id).toList());
        assertFalse(next.hasNext());
        assertTrue(filteredView(0, registry.modId(foreign).orElseThrow(), LifeFilter.REVIVING).cards().isEmpty());
        assertEquals(List.of(archived), filteredView(0, "", LifeFilter.ARCHIVED).cards().stream().map(Card::id).toList());
        assertEquals(List.of(alive), filteredView(0, "", LifeFilter.ALIVE).cards().stream().map(Card::id).toList());

        var replacement = new Companion.Entity(id(102), "minecraft:overworld");
        assertTrue(registry.recordRevival(reviving, replacement, CompanionLives.Trigger.AUTOMATIC, 11));
        String revivingModId = registry.modId(reviving).orElseThrow();
        assertTrue(filteredView(0, revivingModId, LifeFilter.REVIVING).cards().isEmpty());
        assertEquals(List.of(reviving),
                filteredView(0, revivingModId, LifeFilter.ALIVE).cards().stream().map(Card::id).toList());
    }

    @Test
    void quickActionsRequireTheCurrentOwnedSelection() {
        var first = create(id(1), owner);
        var second = create(id(2), owner);
        var foreign = create(id(3), other);
        assertTrue(BoryaSkillMenu.quickTarget(registry, owner, first).isEmpty());
        assertTrue(registry.select(owner, first));
        assertEquals(first, BoryaSkillMenu.quickTarget(registry, owner, first).orElseThrow().id());
        assertTrue(BoryaSkillMenu.quickTarget(registry, owner, second).isEmpty());
        assertTrue(registry.select(owner, foreign));
        assertTrue(BoryaSkillMenu.quickTarget(registry, owner, foreign).isEmpty());
        assertTrue(registry.select(owner, first));
        assertTrue(registry.releaseOwnership(owner, first, registry.find(first).orElseThrow().skills()));
        assertTrue(BoryaSkillMenu.quickTarget(registry, owner, first).isEmpty());
    }

    @Test
    void quickActionPacketsKeepTheirTargetAndAllowOnlyViewRefresh() {
        var menu = new Request(id(10), 1, Action.VIEW, Optional.empty(), Optional.empty());
        var view = new FilteredCatalogRequest(new CatalogRequest(menu, "бор"), LifeFilter.ALIVE, DimensionScope.CURRENT);
        var quick = new QuickActionRequest(view, id(1), QuickAction.RECALL);
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            QuickActionRequest.CODEC.encode(buffer, quick);
            assertEquals(quick, QuickActionRequest.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            buffer.clear();
            QuickActionRequest.CODEC.encode(buffer, quick);
            buffer.setByte(buffer.writerIndex() - 1, QuickAction.values().length);
            assertThrows(DecoderException.class, () -> QuickActionRequest.CODEC.decode(buffer));

            var buy = new Request(id(11), 0, Action.BUY, Optional.of(id(1)), Optional.of("combat"));
            var invalidView = new FilteredCatalogRequest(new CatalogRequest(buy, ""), LifeFilter.ALL, DimensionScope.ALL);
            assertThrows(IllegalArgumentException.class, () -> new QuickActionRequest(invalidView, id(1), QuickAction.STOP));
        } finally {
            buffer.release();
        }
    }

    @Test
    void helpFilterCombinesActionableRevivalWithLoadedLowHealth() {
        var injured = create(id(1), owner);
        var healthy = create(id(2), owner);
        var unavailable = create(id(3), owner);
        var item = afterDeath(4, owner, Mode.ITEM);
        var admin = afterDeath(5, owner, Mode.ADMIN);
        afterDeath(6, owner, Mode.UNLIMITED);
        afterDeath(7, owner, Mode.FINAL);
        create(id(8), owner);
        var foreign = create(id(9), other);
        var injuredBody = new Companion.Entity(id(101), "minecraft:overworld");
        var foreignBody = new Companion.Entity(id(109), "minecraft:the_nether");
        assertTrue(registry.bindEntity(injured, injuredBody));
        assertTrue(registry.bindEntity(healthy, new Companion.Entity(id(102), "minecraft:overworld")));
        assertTrue(registry.bindEntity(unavailable, new Companion.Entity(id(103), "minecraft:overworld")));
        assertTrue(registry.bindEntity(foreign, foreignBody));
        Predicate<Companion.Entity> lowHealth = Set.of(injuredBody, foreignBody)::contains;

        var request = new Request(id(10), 0, Action.VIEW, Optional.empty(), Optional.empty());
        var personal = BoryaSkillMenu.apply(registry, COSTS, owner, request, "бор", LifeFilter.NEEDS_HELP,
                Optional.empty(), lowHealth).view().orElseThrow();
        assertEquals(List.of(injured, item, admin), personal.cards().stream().map(Card::id).toList());

        var catalog = new PublicCatalogRequest(id(11), 0, "бор", LifeFilter.NEEDS_HELP,
                CatalogScope.ALL, NameOrder.ASCENDING);
        var publicView = BoryaSkillMenu.publicCatalog(registry, owner, catalog, lowHealth).view().orElseThrow();
        assertEquals(List.of(injured, item, admin, foreign), publicView.cards().stream().map(Card::id).toList());
        assertTrue(publicView.selected().isEmpty());
        var healed = BoryaSkillMenu.publicCatalog(registry, owner, catalog, foreignBody::equals).view().orElseThrow();
        assertEquals(List.of(item, admin, foreign), healed.cards().stream().map(Card::id).toList());
    }

    @Test
    void lowHealthRequiresPositiveHealthAndIncludesTheQuarterBoundary() {
        assertTrue(BoryaSkillMenu.hasLowHealth(5, 20));
        assertFalse(BoryaSkillMenu.hasLowHealth(Math.nextUp(5f), 20));
        assertFalse(BoryaSkillMenu.hasLowHealth(0, 20));
        assertFalse(BoryaSkillMenu.hasLowHealth(1, Float.POSITIVE_INFINITY));
    }

    @Test
    void dimensionFilterUsesOwnedBindingsAndKeepsAnUnboundEntryInAllDimensions() {
        var here = create(id(1), owner);
        var away = create(id(2), owner);
        var unbound = create(id(3), owner);
        var foreign = create(id(4), other);
        String overworld = "minecraft:overworld";
        String nether = "minecraft:the_nether";
        var awayBody = id(102);
        assertTrue(registry.bindEntity(here, new Companion.Entity(id(101), overworld)));
        assertTrue(registry.bindEntity(away, new Companion.Entity(awayBody, nether)));
        assertTrue(registry.bindEntity(foreign, new Companion.Entity(id(104), nether)));
        send(owner, 0, Action.SELECT, here, null);

        var request = new Request(id(10), 0, Action.VIEW, Optional.empty(), Optional.empty());
        var all = BoryaSkillMenu.apply(registry, COSTS, owner, request, "бор", LifeFilter.ALL).view().orElseThrow();
        assertEquals(List.of(here, away, unbound), all.cards().stream().map(Card::id).toList());

        var current = Optional.of(new DimensionFilter(overworld, true));
        var currentView = BoryaSkillMenu.apply(registry, COSTS, owner, request, "бОР", LifeFilter.ALIVE, current)
                .view().orElseThrow();
        assertEquals(List.of(here), currentView.cards().stream().map(Card::id).toList());

        var elsewhere = Optional.of(new DimensionFilter(overworld, false));
        var elsewhereView = BoryaSkillMenu.apply(registry, COSTS, owner, request, "бор", LifeFilter.ALIVE, elsewhere)
                .view().orElseThrow();
        assertEquals(List.of(away), elsewhereView.cards().stream().map(Card::id).toList());
        assertEquals(here, elsewhereView.selected().orElseThrow().card().id());

        assertTrue(registry.bindEntity(away, new Companion.Entity(awayBody, overworld)));
        var movedView = BoryaSkillMenu.apply(registry, COSTS, owner, request, "бор", LifeFilter.ALIVE, current)
                .view().orElseThrow();
        assertEquals(List.of(here, away), movedView.cards().stream().map(Card::id).toList());
    }

    @Test
    void purchaseUsesTheExplicitCompanionAndDoesNotDebitForForeignOrRepeatedRequests() {
        var first = create(id(1), owner);
        var second = create(id(2), owner);
        registry.grantPoints(first, 2);
        registry.grantPoints(second, 2);
        assertEquals(Result.SELECTED, send(owner, 0, Action.SELECT, first, null).result());
        assertEquals(Result.NO_ACCESS, send(other, 0, Action.BUY, second, "combat").result());
        assertEquals(2, registry.find(second).orElseThrow().skills().availablePoints());

        var purchase = send(owner, 0, Action.BUY, second, "combat");
        assertEquals(Result.PURCHASED, purchase.result());
        assertEquals(first, purchase.view().orElseThrow().selected().orElseThrow().card().id());
        assertEquals(Result.ALREADY_UNLOCKED, send(owner, 0, Action.BUY, second, "combat").result());
        assertEquals(2, registry.find(first).orElseThrow().skills().availablePoints());
        var ledger = registry.find(second).orElseThrow().skills();
        assertEquals(1, ledger.availablePoints());
        assertEquals(Set.of("combat"), ledger.unlockedSkills());
    }

    @Test
    void preservesTicketsAndExplicitTargetAcrossTheWire() {
        var target = create(id(1), owner);
        registry.grantPoints(target, 1);
        send(owner, 0, Action.SELECT, target, null);
        var request = new Request(id(2), 0, Action.BUY, Optional.of(target), Optional.of("combat"));
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            Request.CODEC.encode(buffer, request);
            var decoded = Request.CODEC.decode(buffer);
            assertEquals(request, decoded);
            assertFalse(buffer.isReadable());

            var reply = BoryaSkillMenu.apply(registry, COSTS, owner, decoded, "", LifeFilter.ALL);
            buffer.clear();
            Reply.CODEC.encode(buffer, reply);
            assertEquals(reply, Reply.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            buffer.clear();
            buffer.writeUuid(request.ticket());
            buffer.writeVarInt(CompanionMenuPackets.MAX_PAGE + 1);
            assertThrows(DecoderException.class, () -> Request.CODEC.decode(buffer));

            buffer.clear();
            var catalog = new CatalogRequest(request, "Б".repeat(CompanionMenuPackets.MAX_QUERY_LENGTH));
            CatalogRequest.CODEC.encode(buffer, catalog);
            assertEquals(catalog, CatalogRequest.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            buffer.clear();
            var filteredCatalog = new FilteredCatalogRequest(catalog, LifeFilter.NEEDS_HELP, DimensionScope.OTHER);
            FilteredCatalogRequest.CODEC.encode(buffer, filteredCatalog);
            assertEquals(filteredCatalog, FilteredCatalogRequest.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            buffer.clear();
            CatalogRequest.CODEC.encode(buffer, catalog);
            buffer.writeByte(LifeFilter.values().length);
            assertThrows(DecoderException.class, () -> FilteredCatalogRequest.CODEC.decode(buffer));

            buffer.clear();
            FilteredCatalogRequest.CODEC.encode(buffer, filteredCatalog);
            buffer.setByte(buffer.writerIndex() - 1, DimensionScope.values().length);
            assertThrows(DecoderException.class, () -> FilteredCatalogRequest.CODEC.decode(buffer));

            buffer.clear();
            Request.CODEC.encode(buffer, request);
            buffer.writeString("Б".repeat(CompanionMenuPackets.MAX_QUERY_LENGTH + 1));
            assertThrows(DecoderException.class, () -> CatalogRequest.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void aimedWheelSelectsOnlyTheOwnedCurrentPhysicalBinding() {
        var first = create(id(1), owner);
        var second = create(id(2), owner);
        var foreign = create(id(3), other);
        var firstBody = new Companion.Entity(id(101), "minecraft:overworld");
        var secondBody = new Companion.Entity(id(102), "minecraft:overworld");
        var foreignBody = new Companion.Entity(id(103), "minecraft:overworld");
        assertTrue(registry.bindEntity(first, firstBody));
        assertTrue(registry.bindEntity(second, secondBody));
        assertTrue(registry.bindEntity(foreign, foreignBody));
        assertTrue(registry.select(owner, first));
        assertTrue(registry.select(other, foreign));

        var request = new Open(id(10), Optional.of(new EntityReference(2, secondBody.entityId())));
        var reply = BoryaSkillMenu.openWheel(registry, COSTS, owner, request, Optional.of(secondBody));
        assertEquals(Result.SELECTED, reply.result());
        assertEquals(second, reply.view().orElseThrow().selected().orElseThrow().card().id());
        assertEquals(second, registry.selected(owner).orElseThrow().companionId());

        var before = registry.snapshot();
        var invalidBindings = List.of(Optional.<Companion.Entity>empty(), Optional.of(firstBody),
                Optional.of(new Companion.Entity(secondBody.entityId(), "minecraft:the_nether")));
        for (var binding : invalidBindings) {
            var rejected = BoryaSkillMenu.openWheel(registry, COSTS, owner, request, binding);
            assertEquals(Result.NO_ACCESS, rejected.result());
            assertTrue(rejected.view().isEmpty());
        }
        var foreignRequest = new Open(id(11), Optional.of(new EntityReference(3, foreignBody.entityId())));
        var rejected = BoryaSkillMenu.openWheel(registry, COSTS, owner, foreignRequest, Optional.of(foreignBody));
        assertEquals(Result.NO_ACCESS, rejected.result());
        assertTrue(rejected.view().isEmpty());
        assertEquals(before, registry.snapshot());

        var ordinary = BoryaSkillMenu.openWheel(registry, COSTS, owner,
                new Open(id(12), Optional.empty()), Optional.empty());
        assertEquals(Result.VIEWED, ordinary.result());
        assertEquals(second, ordinary.view().orElseThrow().selected().orElseThrow().card().id());
    }

    @Test
    void wheelPacketsKeepTheOptionalEntityReferenceAndMenuTicket() {
        var body = new EntityReference(57, id(101));
        var open = new Open(id(12), Optional.of(body));
        var response = new Snapshot(new Reply(open.ticket(), Result.VIEWED, Optional.empty()), Optional.of(body));
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            for (var packet : List.of(open, new Open(id(13), Optional.empty()))) {
                Open.CODEC.encode(buffer, packet);
                assertEquals(packet, Open.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
            for (var packet : List.of(response, new Snapshot(response.reply(), Optional.empty()))) {
                Snapshot.CODEC.encode(buffer, packet);
                assertEquals(packet, Snapshot.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void menuCardsExposeModIdAndNeverContainUuidSlices() {
        var first = registry.create(id(101), owner, Optional.of(owner), "Борянский хан").id();
        assertTrue(registry.select(owner, first));
        var view = filteredView(0, "хан1", LifeFilter.ALL);
        assertEquals(1, view.cards().size());
        var card = view.cards().getFirst();
        assertEquals("Борянский хан1", card.modId());
        assertEquals("Борянский хан1", view.selected().orElseThrow().card().modId());
        assertFalse(card.modId().contains(first.toString().substring(0, 8)));

        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            Reply.CODEC.encode(buffer, new Reply(UUID.randomUUID(), Result.VIEWED, Optional.of(view)));
            var decoded = Reply.CODEC.decode(buffer);
            assertEquals("Борянский хан1", decoded.view().orElseThrow().cards().getFirst().modId());
            assertEquals("Борянский хан1", decoded.view().orElseThrow().selected().orElseThrow().card().modId());
        } finally {
            buffer.release();
        }
    }

    private UUID create(UUID companion, UUID player) {
        return registry.create(companion, player, Optional.of(player), "Боря").id();
    }

    private UUID afterDeath(int number, UUID player, Mode mode) {
        var companion = create(id(number), player);
        var policy = new CompanionLives.Policy(mode, mode == Mode.UNLIMITED ? 0 : 1, 0);
        assertTrue(registry.setInitialLifePolicy(companion, policy));
        var body = new Companion.Entity(id(1000 + number), "minecraft:overworld");
        assertTrue(registry.bindEntity(companion, body));
        assertTrue(registry.recordDeath(companion, new CompanionLives.Death(body.entityId(), "test:fall", 10)));
        return companion;
    }

    private CompanionMenuPackets.View filteredView(int page, String query, LifeFilter filter) {
        var request = new Request(UUID.randomUUID(), page, Action.VIEW, Optional.empty(), Optional.empty());
        return BoryaSkillMenu.apply(registry, COSTS, owner, request, query, filter).view().orElseThrow();
    }

    private Reply send(UUID actor, int page, Action action, UUID target, String skill) {
        return send(actor, page, "", action, target, skill);
    }

    private Reply send(UUID actor, int page, String query, Action action, UUID target, String skill) {
        var request = new Request(UUID.randomUUID(), page, action, Optional.ofNullable(target), Optional.ofNullable(skill));
        var reply = BoryaSkillMenu.apply(registry, COSTS, actor, request, query, LifeFilter.ALL);
        assertEquals(request.ticket(), reply.ticket());
        return reply;
    }

    private static UUID id(int number) {
        return new UUID(0, number);
    }
}
