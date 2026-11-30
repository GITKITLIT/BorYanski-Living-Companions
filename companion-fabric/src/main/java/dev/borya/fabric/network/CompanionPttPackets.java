package dev.borya.fabric.network;

import dev.borya.companion.CompanionIds;
import dev.borya.companion.voice.SttProvider;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionPttPackets {
    private CompanionPttPackets() {}

    public record Start(UUID attempt) implements CustomPayload {
        public static final Id<Start> ID = new Id<>(Identifier.of("boryansk", "ptt_start_v2"));
        public static final PacketCodec<RegistryByteBuf, Start> CODEC = PacketCodec.of(
                (packet, buf) -> buf.writeUuid(packet.attempt()), buf -> new Start(buf.readUuid()));

        @Override
        public Id<Start> getId() { return ID; }
    }

    public record Target(UUID companion, String modId, String name) {
        public Target {
            Objects.requireNonNull(companion, "companion");
            Objects.requireNonNull(modId, "modId");
            Objects.requireNonNull(name, "name");
            if (modId.length() > CompanionIds.MAX_ID_LENGTH || name.length() > 64) {
                throw new IllegalArgumentException("Invalid PTT companion target");
            }
        }

        public Target(UUID companion, String name) {
            this(companion, "", name);
        }
    }

    public static final int CHUNK_BYTES = 8 * 1024;

    public record State(UUID attempt, Optional<Target> target) implements CustomPayload {
        public static final Id<State> ID = new Id<>(Identifier.of("boryansk", "ptt_state_v2"));
        public static final PacketCodec<RegistryByteBuf, State> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeUuid(packet.attempt());
            buf.writeBoolean(packet.target().isPresent());
            packet.target().ifPresent(target -> {
                buf.writeUuid(target.companion());
                buf.writeString(target.modId(), CompanionIds.MAX_ID_LENGTH);
                buf.writeString(target.name(), 64);
            });
        }, buf -> new State(buf.readUuid(), buf.readBoolean()
                ? Optional.of(new Target(buf.readUuid(), buf.readString(CompanionIds.MAX_ID_LENGTH),
                        buf.readString(64)))
                : Optional.empty()));

        @Override
        public Id<State> getId() { return ID; }
    }

    /** Blank text closes the attempt without invoking dialogue. This payload never contains audio. */
    public record Finish(UUID attempt, String text) implements CustomPayload {
        public static final Id<Finish> ID = new Id<>(Identifier.of("boryansk", "ptt_finish_v2"));
        public static final PacketCodec<RegistryByteBuf, Finish> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeUuid(packet.attempt());
            buf.writeString(packet.text(), SttProvider.MAX_TEXT_LENGTH);
        }, buf -> new Finish(buf.readUuid(), buf.readString(SttProvider.MAX_TEXT_LENGTH)));

        @Override
        public Id<Finish> getId() { return ID; }
    }
    public record AudioInput(UUID attempt, byte[] samples, boolean last) implements CustomPayload {
        public static final Id<AudioInput> ID = new Id<>(Identifier.of("boryansk", "ptt_audio_v1"));
        public static final PacketCodec<RegistryByteBuf, AudioInput> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeUuid(packet.attempt());
            buf.writeByteArray(packet.samples());
            buf.writeBoolean(packet.last());
        }, buf -> new AudioInput(buf.readUuid(), buf.readByteArray(CHUNK_BYTES), buf.readBoolean()));

        public AudioInput {
            if (samples.length == 0 || samples.length > CHUNK_BYTES || samples.length % 2 != 0) {
                throw new IllegalArgumentException("Invalid PCM packet");
            }
        }

        @Override
        public Id<AudioInput> getId() { return ID; }
    }

    public enum TranscriptStatus { OK, NO_SPEECH, UNAVAILABLE, CONSENT_REQUIRED }

    public record Transcript(UUID attempt, TranscriptStatus status, String text) implements CustomPayload {
        public static final Id<Transcript> ID = new Id<>(Identifier.of("boryansk", "ptt_transcript_v1"));
        public static final PacketCodec<RegistryByteBuf, Transcript> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeUuid(packet.attempt());
            buf.writeEnumConstant(packet.status());
            buf.writeString(packet.text(), SttProvider.MAX_TEXT_LENGTH);
        }, buf -> new Transcript(buf.readUuid(), buf.readEnumConstant(TranscriptStatus.class),
                buf.readString(SttProvider.MAX_TEXT_LENGTH)));

        @Override
        public Id<Transcript> getId() { return ID; }
    }
}
