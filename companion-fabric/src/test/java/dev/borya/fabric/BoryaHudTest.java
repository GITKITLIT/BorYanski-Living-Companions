package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.Companion;
import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionLives.Status;
import dev.borya.companion.CompanionRegistry;
import dev.borya.fabric.network.CompanionHudPackets.Card;
import dev.borya.fabric.network.CompanionHudPackets.Control;
import dev.borya.fabric.network.CompanionHudPackets.Update;
import io.netty.buffer.Unpooled;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

final class BoryaHudTest {
    @Test
    void onlySendsOwnedSelectionAndDropsHealthOnDeath() {
        var registry = new CompanionRegistry(Map.of("combat", 1), CompanionLives.Policy.nineLives(200), 16);
        var owner = UUID.randomUUID();
        var other = UUID.randomUUID();
        var binding = new Companion.Entity(UUID.randomUUID(), "minecraft:overworld");
        var own = registry.createBound(UUID.randomUUID(), owner, Optional.of(owner), "Боря", binding).id();
        var foreign = registry.create(UUID.randomUUID(), other, Optional.of(other), "Боря").id();
        assertTrue(BoryaHud.snapshot(registry, owner, entity -> 25).isEmpty());
        assertTrue(registry.select(owner, foreign));
        assertTrue(BoryaHud.snapshot(registry, owner, entity -> 25).isEmpty());

        assertTrue(registry.select(owner, own));
        assertTrue(registry.setEmergencyStop(owner, own, true));
        assertEquals(Optional.of(new Card(own, "Боря1", "Боря", Status.ALIVE, 9, true, 25)),
                BoryaHud.snapshot(registry, owner, entity -> {
                    assertEquals(binding, entity);
                    return 25;
                }));
        assertEquals(-1, BoryaHud.snapshot(registry, owner, entity -> -1).orElseThrow().healthPercent());

        assertTrue(registry.recordDeath(own, new CompanionLives.Death(binding.entityId(), "minecraft:fall", 10)));
        var update = BoryaHud.snapshot(registry, owner, entity -> {
            throw new AssertionError("A reviving companion has no live health");
        }).orElseThrow();
        assertEquals(Status.REVIVING, update.status());
        assertEquals(8, update.lives());
        assertEquals(-1, update.healthPercent());
    }

    @Test
    void encodesSubscriptionAndEmptyOrPresentCard() {
        var subscription = UUID.randomUUID();
        var control = new Control(subscription, true);
        var card = new Card(UUID.randomUUID(), "Боря1", "Боря", Status.ALIVE, -1, true, 25);
        var present = new Update(subscription, Optional.of(card));
        var empty = new Update(subscription, Optional.empty());
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            Control.CODEC.encode(buffer, control);
            Update.CODEC.encode(buffer, present);
            Update.CODEC.encode(buffer, empty);
            assertEquals(control, Control.CODEC.decode(buffer));
            assertEquals(present, Update.CODEC.decode(buffer));
            assertEquals(empty, Update.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void roundsPositiveHealthAndKeepsUnknownHealthDistinct() {
        assertEquals(25, BoryaHud.healthPercent(5, 20));
        assertEquals(1, BoryaHud.healthPercent(0.01f, 20));
        assertEquals(100, BoryaHud.healthPercent(22, 20));
        assertEquals(-1, BoryaHud.healthPercent(0, 20));
        assertEquals(-1, BoryaHud.healthPercent(Float.NaN, 20));
    }
}
