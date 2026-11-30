package dev.borya.fabric.network;

import dev.borya.companion.CompanionIds;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionVoiceSettingsPackets {
    private CompanionVoiceSettingsPackets() {}

    public record Values(UUID companion, boolean speech, boolean meow, int volume) {
        public Values {
            Objects.requireNonNull(companion, "companion");
            if (volume < 0 || volume > 100) {
                throw new IllegalArgumentException("Invalid voice volume");
            }
        }

        private void encode(RegistryByteBuf buf) {
            buf.writeUuid(companion);
            buf.writeBoolean(speech);
            buf.writeBoolean(meow);
            buf.writeByte(volume);
        }

        private static Values decode(RegistryByteBuf buf) {
            return new Values(buf.readUuid(), buf.readBoolean(), buf.readBoolean(), buf.readUnsignedByte());
        }
    }

    public record Request(Optional<Values> update) implements CustomPayload {
        public static final Id<Request> ID = new Id<>(Identifier.of("boryansk", "voice_settings_request_v2"));
        public static final PacketCodec<RegistryByteBuf, Request> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeBoolean(packet.update().isPresent());
            packet.update().ifPresent(value -> value.encode(buf));
        }, buf -> new Request(buf.readBoolean() ? Optional.of(Values.decode(buf)) : Optional.empty()));

        public Request {
            Objects.requireNonNull(update, "update");
        }

        @Override public Id<Request> getId() { return ID; }
    }

    public record Reply(Optional<Values> settings, String name, String modId, boolean saved) implements CustomPayload {
        public static final Id<Reply> ID = new Id<>(Identifier.of("boryansk", "voice_settings_reply_v2"));
        public static final PacketCodec<RegistryByteBuf, Reply> CODEC = PacketCodec.of((packet, buf) -> {
            buf.writeBoolean(packet.settings().isPresent());
            packet.settings().ifPresent(value -> value.encode(buf));
            buf.writeString(packet.name(), 64);
            buf.writeString(packet.modId(), CompanionIds.MAX_ID_LENGTH);
            buf.writeBoolean(packet.saved());
        }, buf -> new Reply(buf.readBoolean() ? Optional.of(Values.decode(buf)) : Optional.empty(),
                buf.readString(64), buf.readString(CompanionIds.MAX_ID_LENGTH), buf.readBoolean()));

        public Reply {
            Objects.requireNonNull(settings, "settings");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(modId, "modId");
            if (name.length() > 64 || modId.length() > CompanionIds.MAX_ID_LENGTH) {
                throw new IllegalArgumentException("Invalid voice settings reply");
            }
        }

        @Override public Id<Reply> getId() { return ID; }
    }
}
