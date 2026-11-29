package dev.borya.fabric.network;

import dev.borya.companion.CompanionIds;
import dev.borya.companion.CompanionProfile;
import dev.borya.companion.CompanionProfile.Appearance;
import dev.borya.companion.CompanionProfile.Personality;
import dev.borya.companion.CompanionProfile.Sex;
import dev.borya.fabric.network.CompanionWheelPackets.EntityReference;
import io.netty.handler.codec.DecoderException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionProfilePackets {
    public static final int MAX_SYMBOL_LENGTH = 16;
    public static final int MAX_PROMPT_LENGTH = 2_000;

    private CompanionProfilePackets() {}

    public enum Result { VIEWED, SAVED, NO_ACCESS, CONFLICT, THROTTLED, WORLD_UNAVAILABLE }

    public record Change(CompanionProfile expected, CompanionProfile updated) {}

    public record ProfileView(UUID target, String modId, String name, CompanionProfile profile,
            Optional<EntityReference> portrait) {
        public ProfileView {
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(modId, "modId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(portrait, "portrait");
            if (modId.length() > CompanionIds.MAX_ID_LENGTH || name.length() > 64) {
                throw new IllegalArgumentException("Invalid companion profile view");
            }
        }

        public ProfileView(UUID target, String name, CompanionProfile profile, Optional<EntityReference> portrait) {
            this(target, "", name, profile, portrait);
        }
    }

    public record Request(UUID ticket, UUID target, Optional<Change> change) implements CustomPayload {
        public static final Id<Request> ID = new Id<>(Identifier.of("boryansk", "companion_profile_request_v1"));
        public static final PacketCodec<RegistryByteBuf, Request> CODEC = PacketCodec.of(Request::write, Request::read);

        private static Request read(RegistryByteBuf buf) {
            UUID ticket = buf.readUuid();
            UUID target = buf.readUuid();
            var change = buf.readBoolean() ? Optional.of(new Change(readProfile(buf), readProfile(buf)))
                    : Optional.<Change>empty();
            return new Request(ticket, target, change);
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(ticket);
            buf.writeUuid(target);
            buf.writeBoolean(change.isPresent());
            change.ifPresent(value -> {
                writeProfile(buf, value.expected());
                writeProfile(buf, value.updated());
            });
        }

        @Override
        public Id<Request> getId() {
            return ID;
        }
    }

    public record Reply(UUID ticket, Result result, Optional<ProfileView> view) implements CustomPayload {
        public static final Id<Reply> ID = new Id<>(Identifier.of("boryansk", "companion_profile_reply_v1"));
        public static final PacketCodec<RegistryByteBuf, Reply> CODEC = PacketCodec.of(Reply::write, Reply::read);

        private static Reply read(RegistryByteBuf buf) {
            UUID ticket = buf.readUuid();
            var result = readEnum(buf, Result.values());
            var view = buf.readBoolean()
                    ? Optional.of(new ProfileView(buf.readUuid(), buf.readString(CompanionIds.MAX_ID_LENGTH),
                            buf.readString(64), readProfile(buf), EntityReference.readOptional(buf)))
                    : Optional.<ProfileView>empty();
            return new Reply(ticket, result, view);
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(ticket);
            buf.writeByte(result.ordinal());
            buf.writeBoolean(view.isPresent());
            view.ifPresent(value -> {
                buf.writeUuid(value.target());
                buf.writeString(value.modId(), CompanionIds.MAX_ID_LENGTH);
                buf.writeString(value.name(), 64);
                writeProfile(buf, value.profile());
                EntityReference.writeOptional(buf, value.portrait());
            });
        }

        @Override
        public Id<Reply> getId() {
            return ID;
        }
    }

    private static CompanionProfile readProfile(RegistryByteBuf buf) {
        try {
            var appearance = new Appearance(buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt(),
                    buf.readString(MAX_SYMBOL_LENGTH), readEnum(buf, Sex.values()));
            var personality = new Personality(buf.readUnsignedByte(), buf.readUnsignedByte(), buf.readUnsignedByte(),
                    buf.readString(MAX_PROMPT_LENGTH));
            return new CompanionProfile(appearance, personality);
        } catch (IllegalArgumentException invalidProfile) {
            throw new DecoderException("Invalid companion profile", invalidProfile);
        }
    }

    private static void writeProfile(RegistryByteBuf buf, CompanionProfile profile) {
        var appearance = profile.appearance();
        buf.writeInt(appearance.furRgb());
        buf.writeInt(appearance.leftEyeRgb());
        buf.writeInt(appearance.rightEyeRgb());
        buf.writeInt(appearance.collarRgb());
        buf.writeString(appearance.symbol(), MAX_SYMBOL_LENGTH);
        buf.writeByte(appearance.sex().ordinal());
        var personality = profile.personality();
        buf.writeByte(personality.kindness());
        buf.writeByte(personality.courage());
        buf.writeByte(personality.curiosity());
        buf.writeString(personality.prompt(), MAX_PROMPT_LENGTH);
    }

    private static <E> E readEnum(RegistryByteBuf buf, E[] values) {
        int ordinal = buf.readUnsignedByte();
        if (ordinal >= values.length) {
            throw new DecoderException("Unknown companion profile value");
        }
        return values[ordinal];
    }
}
