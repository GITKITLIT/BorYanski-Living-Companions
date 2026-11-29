package dev.borya.fabric.network;

import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionWheelPackets {
    private CompanionWheelPackets() {}

    public record EntityReference(int networkId, UUID uuid) {
        private static Optional<EntityReference> readOptional(RegistryByteBuf buf) {
            return buf.readBoolean() ? Optional.of(new EntityReference(buf.readVarInt(), buf.readUuid()))
                    : Optional.empty();
        }

        private static void writeOptional(RegistryByteBuf buf, Optional<EntityReference> entity) {
            buf.writeBoolean(entity.isPresent());
            entity.ifPresent(value -> {
                buf.writeVarInt(value.networkId());
                buf.writeUuid(value.uuid());
            });
        }
    }

    public record Open(UUID ticket, Optional<EntityReference> aimedAt) implements CustomPayload {
        public static final Id<Open> ID = new Id<>(Identifier.of("boryansk", "companion_wheel_open_v1"));
        public static final PacketCodec<RegistryByteBuf, Open> CODEC = PacketCodec.of(Open::write, Open::read);

        private static Open read(RegistryByteBuf buf) {
            return new Open(buf.readUuid(), EntityReference.readOptional(buf));
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(ticket);
            EntityReference.writeOptional(buf, aimedAt);
        }

        @Override
        public Id<Open> getId() {
            return ID;
        }
    }

    public record Snapshot(Reply reply, Optional<EntityReference> portrait) implements CustomPayload {
        public static final Id<Snapshot> ID = new Id<>(Identifier.of("boryansk", "companion_wheel_snapshot_v1"));
        public static final PacketCodec<RegistryByteBuf, Snapshot> CODEC = PacketCodec.of(Snapshot::write, Snapshot::read);

        private static Snapshot read(RegistryByteBuf buf) {
            return new Snapshot(Reply.CODEC.decode(buf), EntityReference.readOptional(buf));
        }

        private void write(RegistryByteBuf buf) {
            Reply.CODEC.encode(buf, reply);
            EntityReference.writeOptional(buf, portrait);
        }

        @Override
        public Id<Snapshot> getId() {
            return ID;
        }
    }
}
