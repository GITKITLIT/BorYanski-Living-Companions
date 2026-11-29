package dev.borya.fabric.client;

import java.util.UUID;
import net.minecraft.text.Text;

enum BoryaDisplayId {
    ALIAS, HIDDEN, UUID;

    Text label(UUID id) {
        return switch (this) {
            case HIDDEN -> Text.empty();
            case UUID -> Text.literal(id.toString());
            case ALIAS -> alias(id);
        };
    }

    static String shortUuid(UUID id) {
        String value = id.toString();
        return value.substring(value.length() - 8);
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
