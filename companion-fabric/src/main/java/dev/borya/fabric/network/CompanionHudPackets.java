package dev.borya.fabric.network;

import dev.borya.companion.CompanionIds;
import dev.borya.companion.CompanionLives.Status;
import io.netty.handler.codec.DecoderException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionHudPackets {
    private CompanionHudPackets() {}

    public record Control(UUID subscription, boolean enabled) implements CustomPayload {
        public static final Id<Control> ID = new Id<>(Identifier.of("boryansk", "companion_hud_control_v1"));
        public static final PacketCodec<RegistryByteBuf, Control> CODEC = PacketCodec.of(Control::write, Control::read);

        private static Control read(RegistryByteBuf buf) {
            return new Control(buf.readUuid(), buf.readBoolean());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(subscription);
            buf.writeBoolean(enabled);
        }

        @Override
        public Id<Control> getId() {
            return ID;
        }
    }

    public record Update(UUID subscription, Optional<Card> card) implements CustomPayload {
        public static final Id<Update> ID = new Id<>(Identifier.of("boryansk", "companion_hud_update_v2"));
        public static final PacketCodec<RegistryByteBuf, Update> CODEC = PacketCodec.of(Update::write, Update::read);

        private static Update read(RegistryByteBuf buf) {
            var subscription = buf.readUuid();
            return new Update(subscription, buf.readBoolean() ? Optional.of(Card.read(buf)) : Optional.empty());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(subscription);
            buf.writeBoolean(card.isPresent());
            card.ifPresent(value -> value.write(buf));
        }

        @Override
        public Id<Update> getId() {
            return ID;
        }
    }

    public record Card(UUID id, String modId, String name, Status status, int lives, boolean stopped, int healthPercent) {
        public Card {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(modId, "modId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(status, "status");
            if (modId.length() > CompanionIds.MAX_ID_LENGTH || name.length() > 64 || lives < -1
                    || healthPercent < -1 || healthPercent > 100
                    || (status != Status.ALIVE && healthPercent != -1)) {
                throw new IllegalArgumentException("Invalid companion HUD card");
            }
        }

        public Card(UUID id, String name, Status status, int lives, boolean stopped, int healthPercent) {
            this(id, "", name, status, lives, stopped, healthPercent);
        }

        private static Card read(RegistryByteBuf buf) {
            var id = buf.readUuid();
            var modId = buf.readString(CompanionIds.MAX_ID_LENGTH);
            var name = buf.readString(64);
            int state = buf.readUnsignedByte();
            var values = Status.values();
            if (state >= values.length) {
                throw new DecoderException("Unknown companion HUD status");
            }
            return new Card(id, modId, name, values[state], buf.readVarInt(), buf.readBoolean(), buf.readByte());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(id);
            buf.writeString(modId, CompanionIds.MAX_ID_LENGTH);
            buf.writeString(name, 64);
            buf.writeByte(status.ordinal());
            buf.writeVarInt(lives);
            buf.writeBoolean(stopped);
            buf.writeByte(healthPercent);
        }
    }
}
