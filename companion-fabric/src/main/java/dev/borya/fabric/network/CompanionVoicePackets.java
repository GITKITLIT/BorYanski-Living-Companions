package dev.borya.fabric.network;

import dev.borya.companion.voice.CatVoice;
import io.netty.handler.codec.DecoderException;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionVoicePackets {
    public static final int SPEECH = -1;
    public static final int MEOW_VARIANTS = 3;

    private CompanionVoicePackets() {}

    public record Session(UUID generation) implements CustomPayload {
        public static final Id<Session> ID = new Id<>(Identifier.of("boryansk", "voice_session_v1"));
        public static final PacketCodec<RegistryByteBuf, Session> CODEC = PacketCodec.of(
                (value, buffer) -> buffer.writeUuid(value.generation()), buffer -> new Session(buffer.readUuid()));

        @Override
        public Id<Session> getId() {
            return ID;
        }
    }

    public record Source(double x, double y, double z) {
        public Source {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("Invalid companion sound position");
            }
        }
    }

    public record Audio(UUID generation, UUID turn, UUID companion, int volume, int meow,
            Optional<Source> source, byte[] pcm)
            implements CustomPayload {
        public static final Id<Audio> ID = new Id<>(Identifier.of("boryansk", "voice_audio_v1"));
        public static final PacketCodec<RegistryByteBuf, Audio> CODEC = PacketCodec.of(Audio::write, Audio::read);

        public Audio {
            if (volume < 1 || volume > 100 || meow < SPEECH || meow >= MEOW_VARIANTS
                    || pcm.length > CatVoice.MAX_BYTES || (pcm.length & 1) != 0
                    || (meow == SPEECH) != (pcm.length != 0)) {
                throw new IllegalArgumentException("Invalid companion audio");
            }
        }

        private static Audio read(RegistryByteBuf buffer) {
            try {
                UUID generation = buffer.readUuid();
                UUID turn = buffer.readUuid();
                UUID companion = buffer.readUuid();
                int volume = buffer.readUnsignedByte();
                int meow = buffer.readByte();
                var source = buffer.readBoolean() ? Optional.of(new Source(buffer.readDouble(), buffer.readDouble(),
                        buffer.readDouble())) : Optional.<Source>empty();
                return new Audio(generation, turn, companion, volume, meow, source,
                        buffer.readByteArray(CatVoice.MAX_BYTES));
            } catch (IllegalArgumentException error) {
                throw new DecoderException("Invalid companion audio packet", error);
            }
        }

        private void write(RegistryByteBuf buffer) {
            buffer.writeUuid(generation);
            buffer.writeUuid(turn);
            buffer.writeUuid(companion);
            buffer.writeByte(volume);
            buffer.writeByte(meow);
            buffer.writeBoolean(source.isPresent());
            source.ifPresent(position -> {
                buffer.writeDouble(position.x());
                buffer.writeDouble(position.y());
                buffer.writeDouble(position.z());
            });
            buffer.writeByteArray(pcm);
        }

        @Override
        public Id<Audio> getId() {
            return ID;
        }
    }
}
