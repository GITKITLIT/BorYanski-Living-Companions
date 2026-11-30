package dev.borya.companion;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.ParameterizedType;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Versioned registry payload stored by the game adapter in the world save. */
public final class CompanionSnapshotCodec {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final Gson GSON = new GsonBuilder().serializeNulls().registerTypeAdapterFactory(new OptionalFactory())
            .create();
    private static final TypeAdapter<List<Companion>> COMPANIONS = GSON.getAdapter(new TypeToken<List<Companion>>() {});
    private static final TypeAdapter<Map<UUID, UUID>> SELECTIONS = GSON.getAdapter(new TypeToken<Map<UUID, UUID>>() {});
    private static final TypeAdapter<Map<UUID, Set<UUID>>> FAVORITES =
            GSON.getAdapter(new TypeToken<Map<UUID, Set<UUID>>>() {});
    private static final TypeAdapter<CompanionIds.State> IDS = GSON.getAdapter(CompanionIds.State.class);

    private CompanionSnapshotCodec() {}

    public static byte[] encode(CompanionRegistry.Snapshot snapshot) {
        byte[] bytes = GSON.toJson(snapshot).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("Companion snapshot exceeds its size limit");
        }
        return bytes;
    }

    public static CompanionRegistry.Snapshot decode(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid companion snapshot size");
        }
        try (var input = new JsonReader(new InputStreamReader(new ByteArrayInputStream(bytes),
                StandardCharsets.UTF_8.newDecoder()))) {
            Integer version = null;
            List<Companion> companions = null;
            Map<UUID, UUID> selections = null;
            Boolean legacyImported = null;
            Map<UUID, Set<UUID>> favorites = Map.of();
            CompanionIds.State ids = null;
            var fields = new HashSet<String>();
            input.beginObject();
            while (input.hasNext()) {
                String name = input.nextName();
                if (!fields.add(name)) {
                    throw new IllegalArgumentException("Duplicate snapshot field");
                }
                switch (name) {
                    case "version" -> version = input.nextInt();
                    case "companions" -> companions = COMPANIONS.read(input);
                    case "selections" -> selections = SELECTIONS.read(input);
                    case "legacySkillsImported" -> legacyImported = input.nextBoolean();
                    case "favorites" -> favorites = FAVORITES.read(input);
                    case "ids" -> ids = input.peek() == JsonToken.NULL ? skipNull(input) : IDS.read(input);
                    default -> input.skipValue();
                }
            }
            input.endObject();
            if (input.peek() != JsonToken.END_DOCUMENT || version == null || companions == null
                    || selections == null || legacyImported == null) {
                throw new IllegalArgumentException("Incomplete companion snapshot");
            }
            return new CompanionRegistry.Snapshot(version, companions, selections, legacyImported, favorites, ids);
        } catch (IOException | RuntimeException error) {
            // A world can contain private player text. Do not put parsing errors with values into the game log.
            throw new IllegalArgumentException("Invalid companion snapshot payload");
        }
    }

    private static CompanionIds.State skipNull(JsonReader input) throws IOException {
        input.nextNull();
        return null;
    }

    private static final class OptionalFactory implements TypeAdapterFactory {
        @Override
        @SuppressWarnings("unchecked")
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            if (!type.getRawType().equals(Optional.class) || !(type.getType() instanceof ParameterizedType parameterized)) {
                return null;
            }
            var valueAdapter = (TypeAdapter<Object>) gson.getAdapter(TypeToken.get(parameterized.getActualTypeArguments()[0]));
            return (TypeAdapter<T>) new TypeAdapter<Optional<?>>() {
                @Override
                public void write(JsonWriter out, Optional<?> value) throws IOException {
                    valueAdapter.write(out, value.orElse(null));
                }

                @Override
                public Optional<?> read(JsonReader in) throws IOException {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return Optional.empty();
                    }
                    return Optional.ofNullable(valueAdapter.read(in));
                }
            };
        }
    }
}
