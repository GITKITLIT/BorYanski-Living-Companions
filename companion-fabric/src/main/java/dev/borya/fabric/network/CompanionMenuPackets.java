package dev.borya.fabric.network;

import dev.borya.companion.CompanionLives;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionMenuPackets {
    public static final int PAGE_SIZE = 4;
    public static final int MAX_PAGE = 255;
    public static final int MAX_QUERY_LENGTH = 64;
    private static final int MAX_SKILLS = 8;
    private static final int MAX_SKILL_ID = 32;

    private CompanionMenuPackets() {}

    public enum Action { VIEW, SELECT, BUY }

    public enum Result {
        VIEWED, SELECTED, PURCHASED, NO_ACCESS, INACTIVE, UNKNOWN_SKILL, ALREADY_UNLOCKED,
        INSUFFICIENT_POINTS, WORLD_UNAVAILABLE, THROTTLED
    }

    public record Request(UUID ticket, int page, Action action, Optional<UUID> target, Optional<String> skill)
            implements CustomPayload {
        public static final Id<Request> ID = new Id<>(Identifier.of("boryansk", "companion_menu_request_v1"));
        public static final PacketCodec<RegistryByteBuf, Request> CODEC = PacketCodec.of(Request::write, Request::read);

        public Request {
            Objects.requireNonNull(ticket, "ticket");
            Objects.requireNonNull(action, "action");
            if (page < 0 || page > MAX_PAGE || (action == Action.VIEW) == target.isPresent()
                    || (action == Action.BUY) != skill.isPresent()
                    || skill.map(id -> id.isBlank() || id.length() > MAX_SKILL_ID).orElse(false)) {
                throw new IllegalArgumentException("Invalid companion menu action");
            }
        }

        private static Request read(RegistryByteBuf buf) {
            UUID ticket = buf.readUuid();
            int page = readRange(buf, MAX_PAGE);
            Action action = readEnum(buf, Action.values());
            var target = action == Action.VIEW ? Optional.<UUID>empty() : Optional.of(buf.readUuid());
            var skill = action == Action.BUY ? Optional.of(buf.readString(MAX_SKILL_ID)) : Optional.<String>empty();
            return new Request(ticket, page, action, target, skill);
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(ticket);
            buf.writeVarInt(page);
            buf.writeByte(action.ordinal());
            target.ifPresent(buf::writeUuid);
            skill.ifPresent(id -> buf.writeString(id, MAX_SKILL_ID));
        }

        @Override
        public Id<Request> getId() {
            return ID;
        }
    }

    public record CatalogRequest(Request request, String query) implements CustomPayload {
        public static final Id<CatalogRequest> ID = new Id<>(Identifier.of("boryansk", "companion_menu_catalog_v1"));
        public static final PacketCodec<RegistryByteBuf, CatalogRequest> CODEC =
                PacketCodec.of(CatalogRequest::write, CatalogRequest::read);

        public CatalogRequest {
            Objects.requireNonNull(request, "request");
            if (query.length() > MAX_QUERY_LENGTH) {
                throw new IllegalArgumentException("Companion search is too long");
            }
        }

        private static CatalogRequest read(RegistryByteBuf buf) {
            return new CatalogRequest(Request.read(buf), buf.readString(MAX_QUERY_LENGTH));
        }

        private void write(RegistryByteBuf buf) {
            request.write(buf);
            buf.writeString(query, MAX_QUERY_LENGTH);
        }

        @Override
        public Id<CatalogRequest> getId() {
            return ID;
        }
    }

    public record Reply(UUID ticket, Result result, Optional<View> view) implements CustomPayload {
        public static final Id<Reply> ID = new Id<>(Identifier.of("boryansk", "companion_menu_reply_v1"));
        public static final PacketCodec<RegistryByteBuf, Reply> CODEC = PacketCodec.of(Reply::write, Reply::read);

        private static Reply read(RegistryByteBuf buf) {
            UUID ticket = buf.readUuid();
            Result result = readEnum(buf, Result.values());
            return new Reply(ticket, result, buf.readBoolean() ? Optional.of(View.read(buf)) : Optional.empty());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(ticket);
            buf.writeByte(result.ordinal());
            buf.writeBoolean(view.isPresent());
            view.ifPresent(value -> value.write(buf));
        }

        @Override
        public Id<Reply> getId() {
            return ID;
        }
    }

    public record Card(UUID id, String name, String symbol) {
        private static Card read(RegistryByteBuf buf) {
            return new Card(buf.readUuid(), buf.readString(64), buf.readString(16));
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(id);
            buf.writeString(name, 64);
            buf.writeString(symbol, 16);
        }
    }

    public record Skill(String id, int cost, boolean unlocked) {
        private static Skill read(RegistryByteBuf buf) {
            return new Skill(buf.readString(MAX_SKILL_ID), readRange(buf, Integer.MAX_VALUE), buf.readBoolean());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeString(id, MAX_SKILL_ID);
            buf.writeVarInt(cost);
            buf.writeBoolean(unlocked);
        }
    }

    public record Details(Card card, CompanionLives.Status status, int lives, int points, List<Skill> skills) {
        public Details {
            skills = List.copyOf(skills);
            if (skills.size() > MAX_SKILLS || lives < -1 || points < 0) {
                throw new IllegalArgumentException("Invalid companion skill details");
            }
        }

        private static Details read(RegistryByteBuf buf) {
            var card = Card.read(buf);
            var status = readEnum(buf, CompanionLives.Status.values());
            int lives = buf.readVarInt();
            int points = readRange(buf, Integer.MAX_VALUE);
            int count = readRange(buf, MAX_SKILLS);
            var skills = new ArrayList<Skill>(count);
            for (int index = 0; index < count; index++) {
                skills.add(Skill.read(buf));
            }
            return new Details(card, status, lives, points, skills);
        }

        private void write(RegistryByteBuf buf) {
            card.write(buf);
            buf.writeByte(status.ordinal());
            buf.writeVarInt(lives);
            buf.writeVarInt(points);
            buf.writeVarInt(skills.size());
            skills.forEach(skill -> skill.write(buf));
        }
    }

    public record View(int page, boolean hasNext, List<Card> cards, Optional<Details> selected) {
        public View {
            cards = List.copyOf(cards);
            if (page < 0 || page > MAX_PAGE || cards.size() > PAGE_SIZE) {
                throw new IllegalArgumentException("Invalid companion menu page");
            }
        }

        private static View read(RegistryByteBuf buf) {
            int page = readRange(buf, MAX_PAGE);
            boolean hasNext = buf.readBoolean();
            int count = readRange(buf, PAGE_SIZE);
            var cards = new ArrayList<Card>(count);
            for (int index = 0; index < count; index++) {
                cards.add(Card.read(buf));
            }
            return new View(page, hasNext, cards, buf.readBoolean() ? Optional.of(Details.read(buf)) : Optional.empty());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeVarInt(page);
            buf.writeBoolean(hasNext);
            buf.writeVarInt(cards.size());
            cards.forEach(card -> card.write(buf));
            buf.writeBoolean(selected.isPresent());
            selected.ifPresent(details -> details.write(buf));
        }
    }

    private static int readRange(RegistryByteBuf buf, int max) {
        int value = buf.readVarInt();
        if (value < 0 || value > max) {
            throw new DecoderException("Companion menu field out of range");
        }
        return value;
    }

    private static <T> T readEnum(RegistryByteBuf buf, T[] values) {
        int index = buf.readUnsignedByte();
        if (index >= values.length) {
            throw new DecoderException("Unknown companion menu value");
        }
        return values[index];
    }
}
