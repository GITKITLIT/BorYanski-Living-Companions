package dev.borya.fabric.network;

import dev.borya.companion.CompanionCard.LifeFilter;
import dev.borya.companion.CompanionCard.NameOrder;
import dev.borya.companion.CompanionIds;
import dev.borya.companion.CompanionLives;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class CompanionMenuPackets {
    public static final int PAGE_SIZE = 4;
    public static final int MAX_PAGE = 255;
    public static final int MAX_PUBLIC_PAGE = Integer.MAX_VALUE / PAGE_SIZE;
    public static final int MAX_QUERY_LENGTH = 64;
    private static final int MAX_SKILLS = 8;
    private static final int MAX_SKILL_ID = 32;

    private CompanionMenuPackets() {}

    public enum Action { VIEW, SELECT, BUY }

    public enum CatalogScope { ALL, UNOWNED }

    public enum DimensionScope { ALL, CURRENT, OTHER }

    public enum QuickAction { RECALL, STOP, RESUME }

    public enum Result {
        VIEWED, SELECTED, PURCHASED, NO_ACCESS, INACTIVE, UNKNOWN_SKILL, ALREADY_UNLOCKED,
        INSUFFICIENT_POINTS, WORLD_UNAVAILABLE, THROTTLED, FAVORITE_UPDATED, FAVORITE_MISSING, FAVORITE_LIMIT,
        QUICK_SELECTION_CHANGED, RECALLED, RECALL_PLAYER_UNAVAILABLE, RECALL_UNAVAILABLE, RECALL_ATTACHED,
        RECALL_THROTTLED, RECALL_NO_SITE, RECALL_FAILED, STOPPED, STOP_CLEARED
    }

    public record Request(UUID ticket, int page, Action action, Optional<UUID> target, Optional<String> skill)
            implements CustomPayload {
        public static final Id<Request> ID = new Id<>(Identifier.of("boryansk", "companion_menu_request_v2"));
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

    public record FilteredCatalogRequest(CatalogRequest catalog, LifeFilter filter, DimensionScope dimension)
            implements CustomPayload {
        public static final Id<FilteredCatalogRequest> ID =
                new Id<>(Identifier.of("boryansk", "companion_menu_catalog_v3"));
        public static final PacketCodec<RegistryByteBuf, FilteredCatalogRequest> CODEC =
                PacketCodec.of(FilteredCatalogRequest::write, FilteredCatalogRequest::read);

        public FilteredCatalogRequest {
            Objects.requireNonNull(catalog, "catalog");
            Objects.requireNonNull(filter, "filter");
            Objects.requireNonNull(dimension, "dimension");
        }

        private static FilteredCatalogRequest read(RegistryByteBuf buf) {
            return new FilteredCatalogRequest(CatalogRequest.read(buf), readEnum(buf, LifeFilter.values()),
                    readEnum(buf, DimensionScope.values()));
        }

        private void write(RegistryByteBuf buf) {
            catalog.write(buf);
            buf.writeByte(filter.ordinal());
            buf.writeByte(dimension.ordinal());
        }

        @Override
        public Id<FilteredCatalogRequest> getId() {
            return ID;
        }
    }

    public record QuickActionRequest(FilteredCatalogRequest view, UUID target, QuickAction action)
            implements CustomPayload {
        public static final Id<QuickActionRequest> ID =
                new Id<>(Identifier.of("boryansk", "companion_quick_action_v2"));
        public static final PacketCodec<RegistryByteBuf, QuickActionRequest> CODEC =
                PacketCodec.of(QuickActionRequest::write, QuickActionRequest::read);

        public QuickActionRequest {
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(action, "action");
            if (view.catalog().request().action() != Action.VIEW) {
                throw new IllegalArgumentException("A quick action must refresh a personal view");
            }
        }

        private static QuickActionRequest read(RegistryByteBuf buf) {
            return new QuickActionRequest(FilteredCatalogRequest.read(buf), buf.readUuid(),
                    readEnum(buf, QuickAction.values()));
        }

        private void write(RegistryByteBuf buf) {
            view.write(buf);
            buf.writeUuid(target);
            buf.writeByte(action.ordinal());
        }

        @Override
        public Id<QuickActionRequest> getId() {
            return ID;
        }
    }

    public record PublicCatalogRequest(UUID ticket, int page, String query, LifeFilter filter, CatalogScope scope,
            NameOrder order, boolean favoritesOnly) implements CustomPayload {
        public static final Id<PublicCatalogRequest> ID =
                new Id<>(Identifier.of("boryansk", "companion_public_catalog_v2"));
        public static final PacketCodec<RegistryByteBuf, PublicCatalogRequest> CODEC =
                PacketCodec.of(PublicCatalogRequest::write, PublicCatalogRequest::read);

        public PublicCatalogRequest {
            Objects.requireNonNull(ticket, "ticket");
            Objects.requireNonNull(filter, "filter");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(order, "order");
            if (page < 0 || page > MAX_PUBLIC_PAGE || query.length() > MAX_QUERY_LENGTH) {
                throw new IllegalArgumentException("Invalid public catalog request");
            }
        }

        public PublicCatalogRequest(UUID ticket, int page, String query, LifeFilter filter, CatalogScope scope,
                NameOrder order) {
            this(ticket, page, query, filter, scope, order, false);
        }

        private static PublicCatalogRequest read(RegistryByteBuf buf) {
            return new PublicCatalogRequest(buf.readUuid(), readRange(buf, MAX_PUBLIC_PAGE),
                    buf.readString(MAX_QUERY_LENGTH), readEnum(buf, LifeFilter.values()),
                    readEnum(buf, CatalogScope.values()), readEnum(buf, NameOrder.values()), buf.readBoolean());
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(ticket);
            buf.writeVarInt(page);
            buf.writeString(query, MAX_QUERY_LENGTH);
            buf.writeByte(filter.ordinal());
            buf.writeByte(scope.ordinal());
            buf.writeByte(order.ordinal());
            buf.writeBoolean(favoritesOnly);
        }

        @Override
        public Id<PublicCatalogRequest> getId() {
            return ID;
        }
    }

    public record FavoriteRequest(PublicCatalogRequest catalog, UUID target, boolean marked) implements CustomPayload {
        public static final Id<FavoriteRequest> ID = new Id<>(Identifier.of("boryansk", "companion_favorite_v2"));
        public static final PacketCodec<RegistryByteBuf, FavoriteRequest> CODEC =
                PacketCodec.of(FavoriteRequest::write, FavoriteRequest::read);

        private static FavoriteRequest read(RegistryByteBuf buf) {
            return new FavoriteRequest(PublicCatalogRequest.read(buf), buf.readUuid(), buf.readBoolean());
        }

        private void write(RegistryByteBuf buf) {
            catalog.write(buf);
            buf.writeUuid(target);
            buf.writeBoolean(marked);
        }

        @Override
        public Id<FavoriteRequest> getId() {
            return ID;
        }
    }

    public record PublicCatalogReply(Reply reply, Set<UUID> favorites) implements CustomPayload {
        public static final Id<PublicCatalogReply> ID = new Id<>(Identifier.of("boryansk", "companion_public_reply_v2"));
        public static final PacketCodec<RegistryByteBuf, PublicCatalogReply> CODEC =
                PacketCodec.of(PublicCatalogReply::write, PublicCatalogReply::read);

        public PublicCatalogReply {
            favorites = Set.copyOf(favorites);
            if (reply.view().flatMap(View::selected).isPresent()
                    || !cards(reply).stream().map(Card::id).toList().containsAll(favorites)) {
                throw new IllegalArgumentException("Invalid public catalog reply");
            }
        }

        private static PublicCatalogReply read(RegistryByteBuf buf) {
            var reply = Reply.read(buf);
            var cards = cards(reply);
            int marked = buf.readUnsignedByte();
            if ((marked >>> cards.size()) != 0) {
                throw new DecoderException("Favorite flags outside the catalog page");
            }
            var favorites = new HashSet<UUID>();
            for (int index = 0; index < cards.size(); index++) {
                if ((marked & (1 << index)) != 0) {
                    favorites.add(cards.get(index).id());
                }
            }
            return new PublicCatalogReply(reply, favorites);
        }

        private void write(RegistryByteBuf buf) {
            reply.write(buf);
            var cards = cards(reply);
            int marked = 0;
            for (int index = 0; index < cards.size(); index++) {
                if (favorites.contains(cards.get(index).id())) {
                    marked |= 1 << index;
                }
            }
            buf.writeByte(marked);
        }

        private static List<Card> cards(Reply reply) {
            return reply.view().map(View::cards).orElseGet(List::of);
        }

        @Override
        public Id<PublicCatalogReply> getId() {
            return ID;
        }
    }

    public record Reply(UUID ticket, Result result, Optional<View> view) implements CustomPayload {
        public static final Id<Reply> ID = new Id<>(Identifier.of("boryansk", "companion_menu_reply_v2"));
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

    public record Card(UUID id, String modId, String name, String symbol) {
        public Card {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(modId, "modId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(symbol, "symbol");
            if (modId.length() > CompanionIds.MAX_ID_LENGTH || name.length() > 64 || symbol.length() > 16) {
                throw new IllegalArgumentException("Invalid companion menu card");
            }
        }

        public Card(UUID id, String name, String symbol) {
            this(id, "", name, symbol);
        }

        private static Card read(RegistryByteBuf buf) {
            return new Card(buf.readUuid(), buf.readString(CompanionIds.MAX_ID_LENGTH),
                    buf.readString(64), buf.readString(16));
        }

        private void write(RegistryByteBuf buf) {
            buf.writeUuid(id);
            buf.writeString(modId, CompanionIds.MAX_ID_LENGTH);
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
            if (page < 0 || page > MAX_PUBLIC_PAGE || cards.size() > PAGE_SIZE) {
                throw new IllegalArgumentException("Invalid companion menu page");
            }
        }

        private static View read(RegistryByteBuf buf) {
            int page = readRange(buf, MAX_PUBLIC_PAGE);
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
