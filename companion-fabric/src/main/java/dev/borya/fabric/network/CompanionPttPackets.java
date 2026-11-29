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
        public static final Id<Start> ID = new Id<>(Identifier.of("boryansk", "ptt_start_v1"));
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

    public record State(UUID attempt, Optional<Target> target) implements CustomPayload {
        public static final Id<State> ID = new Id<>(Identifier.of("boryansk", "ptt_state_v1"));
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
        public static final Id<Finish> ID = new Id<>(Identifier.of("boryansk", "ptt_finish_v1"));
        public static final PacketCodec<RegistryByteBuf, Finish> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeUuid(packet.attempt());
            buf.writeString(packet.text(), SttProvider.MAX_TEXT_LENGTH);
        }, buf -> new Finish(buf.readUuid(), buf.readString(SttProvider.MAX_TEXT_LENGTH)));

        @Override
        public Id<Finish> getId() { return ID; }
    }
}
