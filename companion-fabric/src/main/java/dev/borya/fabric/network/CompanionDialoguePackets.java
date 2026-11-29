package dev.borya.fabric.network;

import dev.borya.companion.voice.DialogueTiming;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

public final class CompanionDialoguePackets {
    private CompanionDialoguePackets() {}

    public static Text speakerLabel(String name) {
        return Text.literal(name);
    }

    public static Text caption(String name, String reply) {
        return Text.translatable("chat.boryansk.reply", speakerLabel(name), reply);
    }

    public record Thinking(UUID turn, UUID companion, String name) implements CustomPayload {
        public static final Id<Thinking> ID = new Id<>(Identifier.of("boryansk", "dialogue_thinking_v1"));
        public static final PacketCodec<RegistryByteBuf, Thinking> CODEC = PacketCodec.of(
                (value, buffer) -> {
                    buffer.writeUuid(value.turn());
                    buffer.writeUuid(value.companion());
                    buffer.writeString(value.name(), 128);
                }, buffer -> new Thinking(buffer.readUuid(), buffer.readUuid(), buffer.readString(128)));

        @Override
        public Id<Thinking> getId() {
            return ID;
        }
    }

    public record Caption(UUID turn, UUID companion, String reply, int pauseMillis, boolean awaitSpeech)
            implements CustomPayload {
        public static final Id<Caption> ID = new Id<>(Identifier.of("boryansk", "dialogue_caption_v1"));
        public static final PacketCodec<RegistryByteBuf, Caption> CODEC = PacketCodec.of(
                (value, buffer) -> {
                    buffer.writeUuid(value.turn());
                    buffer.writeUuid(value.companion());
                    buffer.writeString(value.reply(), 512);
                    buffer.writeVarInt(value.pauseMillis());
                    buffer.writeBoolean(value.awaitSpeech());
                }, buffer -> new Caption(buffer.readUuid(), buffer.readUuid(), buffer.readString(512),
                        buffer.readVarInt(), buffer.readBoolean()));

        public Caption {
            if (pauseMillis < 0 || pauseMillis > DialogueTiming.THINKING_MS) {
                throw new IllegalArgumentException("Invalid pause for companion caption");
            }
        }

        @Override
        public Id<Caption> getId() {
            return ID;
        }
    }

    public record Resolution(UUID turn, UUID companion, boolean fallback) implements CustomPayload {
        public static final Id<Resolution> ID = new Id<>(Identifier.of("boryansk", "dialogue_resolution_v1"));
        public static final PacketCodec<RegistryByteBuf, Resolution> CODEC = PacketCodec.of(
                (value, buffer) -> {
                    buffer.writeUuid(value.turn());
                    buffer.writeUuid(value.companion());
                    buffer.writeBoolean(value.fallback());
                }, buffer -> new Resolution(buffer.readUuid(), buffer.readUuid(), buffer.readBoolean()));

        @Override
        public Id<Resolution> getId() {
            return ID;
        }
    }
}
