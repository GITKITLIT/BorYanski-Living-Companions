package dev.borya.fabric;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.borya.companion.CompanionRegistry;
import dev.borya.companion.voice.CatVoice;
import dev.borya.fabric.network.CompanionVoicePackets.Audio;
import dev.borya.fabric.network.CompanionDialoguePackets;
import dev.borya.fabric.network.CompanionDialoguePackets.Caption;
import dev.borya.fabric.network.CompanionDialoguePackets.Resolution;
import dev.borya.fabric.network.CompanionDialoguePackets.Thinking;
import dev.borya.fabric.network.CompanionVoicePackets.Source;
import dev.borya.fabric.network.CompanionPttPackets;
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
        var turn = UUID.randomUUID();
        var companion = UUID.randomUUID();
        var speech = new Audio(turn, companion, 75, -1, Optional.of(new Source(3, 69, -7)), new byte[]{0, -1, 0, 1});
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            var thinking = new Thinking(turn, companion, "Боря1", "Боря");
            Thinking.CODEC.encode(buffer, thinking);
            assertEquals(thinking, Thinking.CODEC.decode(buffer));
            var speaker = CompanionDialoguePackets.speakerLabel("Боря", "Боря1").getString();
            assertEquals("Боря · Боря1", speaker);
            assertFalse(speaker.contains(companion.toString()));
            var caption = new Caption(turn, companion, "Я рядом.", 710, true);
            Caption.CODEC.encode(buffer, caption);
            assertEquals(caption, Caption.CODEC.decode(buffer));
            var fallback = new Resolution(turn, companion, true);
            Resolution.CODEC.encode(buffer, fallback);
            assertEquals(fallback, Resolution.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
            assertThrows(IllegalArgumentException.class, () -> new Caption(turn, companion, "Too late.", 801, true));
            buffer.clear();
            Audio.CODEC.encode(buffer, speech);
            var decoded = Audio.CODEC.decode(buffer);
            assertEquals(turn, decoded.turn());
            assertEquals(companion, decoded.companion());
            assertEquals(speech.source(), decoded.source());
            assertArrayEquals(speech.pcm(), decoded.pcm());
            assertFalse(buffer.isReadable());
            assertThrows(IllegalArgumentException.class,
                    () -> new Audio(turn, companion, 75, -1, Optional.empty(), new byte[CatVoice.MAX_BYTES + 2]));
            assertThrows(IllegalArgumentException.class,
                    () -> new Audio(turn, companion, 75, 1, Optional.empty(), speech.pcm()));
        } finally {
            buffer.release();
        }
    }

    @Test
    void pttTargetPacketPreservesModId() {
        var attempt = UUID.randomUUID();
        var companion = UUID.randomUUID();
        var state = new CompanionPttPackets.State(attempt,
                Optional.of(new CompanionPttPackets.Target(companion, "Борянский хан3", "Борянский хан")));
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            CompanionPttPackets.State.CODEC.encode(buffer, state);
            var decoded = CompanionPttPackets.State.CODEC.decode(buffer);
            assertEquals(state, decoded);
            assertEquals("Борянский хан3", decoded.target().orElseThrow().modId());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
