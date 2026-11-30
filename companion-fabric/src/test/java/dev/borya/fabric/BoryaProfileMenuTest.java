package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.CompanionLives;
import dev.borya.companion.CompanionProfile;
import dev.borya.companion.CompanionProfile.Appearance;
import dev.borya.companion.CompanionProfile.Personality;
import dev.borya.companion.CompanionProfile.Sex;
import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.CompanionSnapshotCodec;
import dev.borya.fabric.network.CompanionProfilePackets;
import dev.borya.fabric.network.CompanionProfilePackets.Change;
import dev.borya.fabric.network.CompanionProfilePackets.Reply;
import dev.borya.fabric.network.CompanionProfilePackets.Request;
import dev.borya.fabric.network.CompanionProfilePackets.Result;
import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

final class BoryaProfileMenuTest {
    private static final Map<String, Integer> COSTS = Map.of("combat", 1);
    private static final CompanionLives.Policy POLICY = CompanionLives.Policy.nineLives(50);
    private static final CompanionProfile ORIGINAL = CompanionProfile.defaults();
    private static final CompanionProfile UPDATED = new CompanionProfile(
            new Appearance(0x862980, 0x78E1FF, 0xCFBB00, 0xFFA900, "Луна", Sex.FEMALE),
            new Personality(23, 48, 96, "Любит прятать в сундуке карты."));

    private final CompanionRegistry registry = new CompanionRegistry(COSTS, POLICY, 16);
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void profileIsPrivateAndPersistsForOnlyTheSelectedCompanion() {
        var first = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Боря").id();
        var second = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Боря").id();
        var foreign = registry.create(UUID.randomUUID(), other, Optional.of(other), "Боря").id();
        assertTrue(registry.select(owner, first));
        var view = submit(owner, first, null);
        assertEquals(Result.VIEWED, view.result());
        assertEquals("Боря1", view.view().orElseThrow().modId());
        assertEquals(ORIGINAL, view.view().orElseThrow().profile());
        assertEquals(Result.NO_ACCESS, submit(owner, second, new Change(ORIGINAL, UPDATED)).result());
        assertTrue(submit(other, first, null).view().isEmpty());
        assertTrue(submit(owner, foreign, null).view().isEmpty());

        var saved = submit(owner, first, new Change(ORIGINAL, UPDATED));
        assertEquals(Result.SAVED, saved.result());
        assertEquals(Result.SAVED, submit(owner, first, new Change(ORIGINAL, UPDATED)).result());
        var stale = submit(owner, first, new Change(ORIGINAL, new CompanionProfile(
                ORIGINAL.appearance(), new Personality(40, 50, 60, "Другой черновик"))));
        assertEquals(Result.CONFLICT, stale.result());
        assertEquals(UPDATED, stale.view().orElseThrow().profile());

        var bytes = CompanionSnapshotCodec.encode(registry.snapshot());
        var restored = CompanionRegistry.restore(COSTS, POLICY, 16, CompanionSnapshotCodec.decode(bytes));
        assertEquals(UPDATED, restored.find(first).orElseThrow().profile());
        assertEquals(ORIGINAL, restored.find(second).orElseThrow().profile());
        assertEquals(ORIGINAL, restored.find(foreign).orElseThrow().profile());
    }

    @Test
    void profilePacketsRoundTripAndRejectInvalidColor() {
        var first = registry.create(UUID.randomUUID(), owner, Optional.of(owner), "Боря").id();
        assertTrue(registry.select(owner, first));
        var request = new Request(UUID.randomUUID(), first, Optional.of(new Change(ORIGINAL, UPDATED)));
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            Request.CODEC.encode(buffer, request);
            assertEquals(request, Request.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());

            var result = BoryaProfileMenu.apply(registry, owner, request,
                    companion -> Optional.of(new EntityReference(27, UUID.randomUUID())));
            buffer.clear();
            Reply.CODEC.encode(buffer, result);
            var decoded = Reply.CODEC.decode(buffer);
            assertEquals(result, decoded);
            assertEquals("Боря1", decoded.view().orElseThrow().modId());
            assertFalse(buffer.isReadable());

            buffer.clear();
            buffer.writeUuid(request.ticket());
            buffer.writeUuid(first);
            buffer.writeBoolean(true);
            buffer.writeInt(-1);
            buffer.writeInt(0);
            buffer.writeInt(0);
            buffer.writeInt(0);
            buffer.writeString("", CompanionProfilePackets.MAX_SYMBOL_LENGTH);
            buffer.writeByte(0);
            assertThrows(DecoderException.class, () -> Request.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private Reply submit(UUID actor, UUID target, Change change) {
        var request = new Request(UUID.randomUUID(), target, Optional.ofNullable(change));
        return BoryaProfileMenu.apply(registry, actor, request, companion -> Optional.empty());
    }
}
