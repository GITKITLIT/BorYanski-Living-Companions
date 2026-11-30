package dev.borya.fabric.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record CompanionCloudConsent(int mask) implements CustomPayload {
    public static final int READ = -1;
    public static final int STT = 1;
    public static final int LLM = 2;
    public static final int TTS = 4;
    public static final Id<CompanionCloudConsent> ID = new Id<>(Identifier.of("boryansk", "cloud_consent_v1"));
    public static final PacketCodec<RegistryByteBuf, CompanionCloudConsent> CODEC = PacketCodec.of(
            (packet, buf) -> buf.writeByte(packet.mask()), buf -> new CompanionCloudConsent(buf.readByte()));

    @Override
    public Id<CompanionCloudConsent> getId() { return ID; }
}
