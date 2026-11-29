package dev.borya.fabric.client;

import java.util.UUID;
import net.minecraft.text.Text;

public enum BoryaDisplayId {
    MOD_ID, ALIAS, HIDDEN;

    public Text label(String modId, UUID decorativeSeed) {
        return switch (this) {
            case HIDDEN -> Text.empty();
            case MOD_ID -> formatModId(modId);
            case ALIAS -> decorativeSeed == null ? formatModId(modId) : alias(decorativeSeed);
        };
    }

    public static Text formatModId(String modId) {
        return modId == null || modId.isBlank() ? Text.empty() : Text.literal(modId);
    }

    private static Text alias(UUID id) {
        // Name components come from different sections of the stable, mixed identifier.
        long value = id.getMostSignificantBits() ^ Long.rotateLeft(id.getLeastSignificantBits(), 23);
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        return Text.translatable("boryansk.id.alias",
                word("role", value, 0), word("adjective", value, 5), word("place", value, 10));
    }

    private static Text word(String category, long value, int shift) {
        return Text.translatable("boryansk.id.alias." + category + "." + ((value >>> shift) & 31));
    }
}
