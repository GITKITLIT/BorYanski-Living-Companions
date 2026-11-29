package dev.borya.fabric;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.NbtByte;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtInt;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtLong;
import net.minecraft.nbt.NbtShort;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.nbt.NbtString;

record BoryaLegacySkills(long spentPoints, Set<String> unlocks, int archivedUnlocks, String sha256) {
    static final String INPUT_FILE = "boryansk_legacy_skills.dat";
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_UNLOCKS = 256;

    BoryaLegacySkills {
        unlocks = Set.copyOf(unlocks);
    }

    static BoryaLegacySkills read(Path input) throws IOException {
        var attributes = Files.readAttributes(input, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > MAX_BYTES) {
            throw new IOException("Invalid legacy skills file");
        }
        byte[] bytes;
        try (var stream = Files.newInputStream(input, LinkOption.NOFOLLOW_LINKS)) {
            bytes = stream.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) {
            throw new IOException("Legacy skills file exceeds the size limit");
        }
        var root = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtSizeTracker.of(MAX_BYTES));
        if (!(root.get("data") instanceof NbtCompound data)
                || !(data.get("открытые") instanceof NbtList list) || list.size() > MAX_UNLOCKS) {
            throw new IllegalArgumentException("Invalid WorldSkills NBT fields");
        }
        long spent = switch (data.get("очкиБориВзято")) {
            case NbtByte value -> value.longValue();
            case NbtShort value -> value.longValue();
            case NbtInt value -> value.longValue();
            case NbtLong value -> value.longValue();
            case null, default -> throw new IllegalArgumentException("Invalid legacy spent points");
        };
        if (spent < 0) {
            throw new IllegalArgumentException("Negative legacy spent points");
        }
        var skills = new HashSet<String>();
        int archived = 0;
        for (var element : list) {
            if (!(element instanceof NbtString value)) {
                throw new IllegalArgumentException("Legacy skill IDs must be strings");
            }
            String id = value.asString();
            if (id.isBlank() || id.length() > 128 || id.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid legacy skill ID");
            }
            if (id.equals("borya.бой")) {
                skills.add("combat");
            } else if (id.equals("borya.шахта")) {
                skills.add("mining");
            } else if (skills.add("legacy:" + id)) {
                archived++;
            }
        }
        return new BoryaLegacySkills(spent, skills, archived, HexFormat.of().formatHex(digest().digest(bytes)));
    }

    String confirmation(UUID target, UUID owner, int availablePoints) {
        var hash = digest();
        hash.update(HexFormat.of().parseHex(sha256));
        var fields = ByteBuffer.allocate(4 * Long.BYTES + Integer.BYTES)
                .putLong(target.getMostSignificantBits()).putLong(target.getLeastSignificantBits())
                .putLong(owner.getMostSignificantBits()).putLong(owner.getLeastSignificantBits())
                .putInt(availablePoints);
        return HexFormat.of().formatHex(hash.digest(fields.array()));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }
}
