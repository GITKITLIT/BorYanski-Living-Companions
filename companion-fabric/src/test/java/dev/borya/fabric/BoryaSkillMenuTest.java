package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionMenuPackets;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.Card;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Result;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

final class BoryaSkillMenuTest {
    private static final Map<String, Integer> COSTS = Map.of("combat", 1, "mining", 1);

    private final CompanionRegistry registry = new CompanionRegistry(COSTS, CompanionLives.Policy.nineLives(200), 16);
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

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

        var match = send(owner, 0, "000000000005", Action.SELECT, id(5), null);
        assertEquals(Result.SELECTED, match.result());
        var matchView = match.view().orElseThrow();
        assertEquals(List.of(id(5)), matchView.cards().stream().map(Card::id).toList());
        assertEquals(id(5), matchView.selected().orElseThrow().card().id());

        var denied = send(owner, 0, foreign.toString(), Action.SELECT, foreign, null);
        assertEquals(Result.NO_ACCESS, denied.result());
        assertTrue(denied.view().orElseThrow().cards().isEmpty());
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

            var reply = BoryaSkillMenu.apply(registry, COSTS, owner, decoded, "");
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
            Request.CODEC.encode(buffer, request);
            buffer.writeString("Б".repeat(CompanionMenuPackets.MAX_QUERY_LENGTH + 1));
            assertThrows(DecoderException.class, () -> CatalogRequest.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private UUID create(UUID companion, UUID player) {
        return registry.create(companion, player, Optional.of(player), "Боря").id();
    }

    private Reply send(UUID actor, int page, Action action, UUID target, String skill) {
        return send(actor, page, "", action, target, skill);
    }

    private Reply send(UUID actor, int page, String query, Action action, UUID target, String skill) {
        var request = new Request(UUID.randomUUID(), page, action, Optional.ofNullable(target), Optional.ofNullable(skill));
        var reply = BoryaSkillMenu.apply(registry, COSTS, actor, request, query);
        assertEquals(request.ticket(), reply.ticket());
        return reply;
    }

    private static UUID id(int number) {
        return new UUID(0, number);
    }
}
