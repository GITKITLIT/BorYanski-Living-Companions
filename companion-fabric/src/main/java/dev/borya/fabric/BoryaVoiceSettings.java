package dev.borya.fabric;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;

record BoryaVoiceSettings(boolean speech, boolean meow, int volume) {
    static final BoryaVoiceSettings DEFAULT = new BoryaVoiceSettings(true, true, 75);

    BoryaVoiceSettings {
        if (volume < 0 || volume > 100) {
            throw new IllegalArgumentException("Expected a companion volume between 0 and 100");
        }
    }

    static BoryaVoiceSettings read(NbtCompound data) {
        if (!data.contains("speech", NbtElement.BYTE_TYPE) || !data.contains("meow", NbtElement.BYTE_TYPE)
                || !data.contains("volume", NbtElement.INT_TYPE)) {
            throw new IllegalArgumentException("Invalid companion voice settings");
        }
        return new BoryaVoiceSettings(data.getBoolean("speech"), data.getBoolean("meow"), data.getInt("volume"));
    }

    NbtCompound write() {
        var data = new NbtCompound();
        data.putBoolean("speech", speech);
        data.putBoolean("meow", meow);
        data.putInt("volume", volume);
        return data;
    }
}
