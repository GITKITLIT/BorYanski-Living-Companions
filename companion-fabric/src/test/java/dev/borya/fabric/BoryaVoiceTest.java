package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.voice.CatVoice;
import dev.borya.fabric.network.CompanionVoicePackets.Audio;
import dev.borya.fabric.network.CompanionVoicePackets.Session;
import dev.borya.fabric.network.CompanionVoicePackets.Source;
import io.netty.buffer.Unpooled;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

final class BoryaVoiceTest {
    @Test
    void twoCompanionsKeepSeparateVoiceSettingsAfterWorldReload() {
        var owner = UUID.randomUUID();
        var other = UUID.randomUUID();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var registry = new CompanionRegistry(BoryaWorldState.SKILL_COSTS, BoryaWorldState.DEFAULT_LIVES, 16);
        registry.create(first, owner, Optional.of(owner), "Боря");
        registry.create(second, owner, Optional.of(owner), "Боря");
        var state = new BoryaWorldState(registry);
        var nbt = state.writeNbt(new NbtCompound(), DynamicRegistryManager.EMPTY);
        assertEquals(BoryaVoiceSettings.DEFAULT, BoryaWorldState.read(nbt, DynamicRegistryManager.EMPTY).voice(first));
        assertTrue(state.setVoice(owner, first, new BoryaVoiceSettings(false, true, 37)));
        assertTrue(state.setVoice(owner, second, new BoryaVoiceSettings(true, false, 84)));
        assertFalse(state.setVoice(other, first, BoryaVoiceSettings.DEFAULT));
        var reloaded = BoryaWorldState.read(state.writeNbt(new NbtCompound(), DynamicRegistryManager.EMPTY),
                DynamicRegistryManager.EMPTY);
        assertEquals(new BoryaVoiceSettings(false, true, 37), reloaded.voice(first));
        assertEquals(new BoryaVoiceSettings(true, false, 84), reloaded.voice(second));
    }

    @Test
    void audioCodecKeepsIdentityAndRejectsOversizedOrMismatchedAudio() {
        var generation = UUID.randomUUID();
        var turn = UUID.randomUUID();
        var companion = UUID.randomUUID();
        var speech = new Audio(generation, turn, companion, 75, -1, Optional.of(new Source(3, 69, -7)), new byte[]{0, -1, 0, 1});
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            var start = new Session(generation);
            Session.CODEC.encode(buffer, start);
            assertEquals(start, Session.CODEC.decode(buffer));
            buffer.clear();
            Audio.CODEC.encode(buffer, speech);
            var decoded = Audio.CODEC.decode(buffer);
            assertEquals(generation, decoded.generation());
            assertEquals(turn, decoded.turn());
            assertEquals(companion, decoded.companion());
            assertEquals(speech.source(), decoded.source());
            assertArrayEquals(speech.pcm(), decoded.pcm());
            assertFalse(buffer.isReadable());
            assertThrows(IllegalArgumentException.class,
                    () -> new Audio(generation, turn, companion, 75, -1, Optional.empty(), new byte[CatVoice.MAX_BYTES + 2]));
            assertThrows(IllegalArgumentException.class,
                    () -> new Audio(generation, turn, companion, 75, 1, Optional.empty(), speech.pcm()));
        } finally {
            buffer.release();
        }
    }
}
