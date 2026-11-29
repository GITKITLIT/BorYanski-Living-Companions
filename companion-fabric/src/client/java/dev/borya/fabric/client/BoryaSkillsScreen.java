package dev.borya.fabric.client;

import dev.borya.companion.CompanionCard.LifeFilter;
import dev.borya.companion.CompanionCard.NameOrder;
import dev.borya.companion.CompanionLives;
import dev.borya.fabric.network.CompanionMenuPackets;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.Card;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogScope;
import dev.borya.fabric.network.CompanionMenuPackets.Details;
import dev.borya.fabric.network.CompanionMenuPackets.DimensionScope;
import dev.borya.fabric.network.CompanionMenuPackets.FavoriteRequest;
import dev.borya.fabric.network.CompanionMenuPackets.FilteredCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogReply;
import dev.borya.fabric.network.CompanionMenuPackets.PublicCatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.QuickAction;
import dev.borya.fabric.network.CompanionMenuPackets.QuickActionRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Skill;
import dev.borya.fabric.network.CompanionMenuPackets.View;
import dev.borya.fabric.network.CompanionProfilePackets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

final class BoryaSkillsScreen extends Screen {
    private static final int PANEL_HEIGHT = 232;
    private static final int SEARCH_BUTTON_WIDTH = 60;
    private static final int ACTIONS_BUTTON_WIDTH = 70;
    private static final int SEARCH_Y = 29;
    private static final int COMPANION_NAV_Y = 151;
    private static final int SKILL_NAV_Y = 165;
    private static final int SKILLS_PER_PAGE = 2;
    private static final long REPLY_TIMEOUT_MS = 5_000;
    private static final int HEADING = 0xFFEACB97;
    private static final int BODY = 0xFFF2EDE5;
    private static final int MUTED = 0xFFC6BEB2;
    private static final int HUD_OPTIONS_WIDTH = 110;
    private static final int VIEW_MODE_WIDTH = 84;
    private static final int PROFILE_BUTTON_WIDTH = 64;

    private final BoryaHudSettings hudSettings;
    private final BoryaCenterSettings centerSettings;
    private final Consumer<UUID> onInteraction;
    private final Map<String, ClickableWidget> buttons = new HashMap<>();
    private String focusKey;
    private TextFieldWidget searchField;
    private boolean lifeFilterSupported;
    private boolean publicCatalogSupported;
    private boolean quickActionsSupported;
    private boolean profileSupported;
    private boolean publicCatalog;
    private boolean showActions;
    private UUID inspectedId;
    private Set<UUID> visibleFavorites = Set.of();
    private SearchCriteria appliedSearch = new SearchCriteria("", LifeFilter.ALL, CatalogScope.ALL, NameOrder.ASCENDING,
            false, DimensionScope.ALL);
    private SearchCriteria submittedSearch = appliedSearch;
    private View view;
    private UUID pending;
    private UUID pendingTarget;
    private long sentAt;
    private long profileRefreshAt;
    private boolean opened;
    private boolean needsLayout;
    private int skillPage;
    private Text status;
    private int left;
    private int top;
    private int panelWidth;
    private int listWidth;
    private int detailsX;
    private int detailsWidth;

    BoryaSkillsScreen(BoryaHudSettings hudSettings, BoryaCenterSettings centerSettings, Consumer<UUID> onInteraction) {
        super(label("title"));
        this.hudSettings = hudSettings;
        this.centerSettings = centerSettings;
        this.onInteraction = onInteraction;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 12, 492);
        left = (width - panelWidth) / 2;
        top = Math.max(0, (height - PANEL_HEIGHT) / 2);
        listWidth = panelWidth * 2 / 5 - 14;
        detailsX = left + listWidth + 22;
        detailsWidth = left + panelWidth - 10 - detailsX;

        if (!opened) {
            profileSupported = ClientPlayNetworking.canSend(CompanionProfilePackets.Request.ID);
            lifeFilterSupported = ClientPlayNetworking.canSend(FilteredCatalogRequest.ID);
            publicCatalogSupported = ClientPlayNetworking.canSend(PublicCatalogRequest.ID);
            quickActionsSupported = ClientPlayNetworking.canSend(QuickActionRequest.ID);
            if (lifeFilterSupported || ClientPlayNetworking.canSend(CatalogRequest.ID)) {
                var prompt = label("search_hint");
                searchField = new TextFieldWidget(textRenderer, detailsX, top + SEARCH_Y, detailsWidth, 19, prompt);
                searchField.setMaxLength(CompanionMenuPackets.MAX_QUERY_LENGTH);
                searchField.setPlaceholder(prompt);
            }
            opened = true;
            request(0, Action.VIEW, null, null);
        }
        if (searchField != null) {
            searchField.setDimensionsAndPosition(detailsWidth - SEARCH_BUTTON_WIDTH - 6, 19, detailsX, top + SEARCH_Y);
        }
        rebuild();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (searchField != null && getFocused() == searchField
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            search(appliedSearch.filter(), appliedSearch.scope());
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        if (pending != null && Util.getMeasuringTimeMs() - sentAt >= REPLY_TIMEOUT_MS) {
            pending = null;
            pendingTarget = null;
            view = null;
            skillPage = 0;
            status = label("timeout");
            needsLayout = true;
        }
        if (profileRefreshAt != 0 && pending == null && Util.getMeasuringTimeMs() >= profileRefreshAt) {
            profileRefreshAt = 0;
            refresh();
        }
        if (needsLayout) {
            rebuild();
        }
    }

    private void request(int page, Action action, UUID target, String skill) {
        request(page, action, target, skill, appliedSearch);
    }

    private void request(int page, Action action, UUID target, String skill, SearchCriteria search) {
        if (pending != null) {
            return;
        }
        var ticket = UUID.randomUUID();
        send(ticket, payload(ticket, page, action, target, skill, search), search, target);
    }

    private void send(UUID ticket, CustomPayload payload, SearchCriteria search, UUID target) {
        if (!ClientPlayNetworking.canSend(payload.getId())) {
            view = null;
            skillPage = 0;
            status = label("server_unavailable");
            needsLayout = true;
            return;
        }
        pending = ticket;
        pendingTarget = target;
        submittedSearch = search;
        sentAt = Util.getMeasuringTimeMs();
        status = label("loading");
        needsLayout = true;
        ClientPlayNetworking.send(payload);
    }

    private CustomPayload payload(UUID ticket, int page, Action action, UUID target, String skill, SearchCriteria search) {
        if (publicCatalog) {
            return catalogRequest(ticket, page, search);
        }
        var request = new Request(ticket, page, action, Optional.ofNullable(target), Optional.ofNullable(skill));
        if (lifeFilterSupported && search.isFiltered(false)) {
            return filteredCatalogRequest(request, search);
        }
        return search.query().isEmpty() ? request : new CatalogRequest(request, search.query());
    }

    private static FilteredCatalogRequest filteredCatalogRequest(Request request, SearchCriteria search) {
        return new FilteredCatalogRequest(new CatalogRequest(request, search.query()), search.filter(), search.dimension());
    }

    private static PublicCatalogRequest catalogRequest(UUID ticket, int page, SearchCriteria search) {
        return new PublicCatalogRequest(ticket, page, search.query(), search.filter(), search.scope(), search.order(),
                search.favoritesOnly());
    }

    void accept(Reply reply) {
        if (!publicCatalog) {
            accept(reply, Set.of());
        }
    }

    void accept(PublicCatalogReply reply) {
        if (publicCatalog) {
            accept(reply.reply(), reply.favorites());
        }
    }

    private void accept(Reply reply, Set<UUID> favorites) {
        if (!reply.ticket().equals(pending)) {
            return;
        }
        UUID previous = selectedId();
        UUID target = pendingTarget;
        pending = null;
        pendingTarget = null;
        switch (reply.result()) {
            case THROTTLED -> status = label("result.throttled");
            case WORLD_UNAVAILABLE -> {
                view = null;
                status = label("result.world_unavailable");
            }
            default -> {
                view = reply.view().orElse(null);
                appliedSearch = submittedSearch;
                visibleFavorites = favorites;
                if (publicCatalog && inspectedCard() == null) {
                    inspectedId = null;
                }
                status = switch (reply.result()) {
                    case VIEWED, SELECTED -> null;
                    default -> label("result." + reply.result().name().toLowerCase(Locale.ROOT));
                };
            }
        }
        if (target != null && target.equals(selectedId())) {
            switch (reply.result()) {
                case SELECTED, PURCHASED, RECALLED, STOPPED, STOP_CLEARED -> onInteraction.accept(target);
                default -> { }
            }
        }
        if (!Objects.equals(previous, selectedId())) {
            skillPage = 0;
        }
        var details = selected();
        if (details != null) {
            skillPage = Math.min(skillPage, lastSkillPage(details));
        }
        needsLayout = true;
    }

    private void rebuild() {
        needsLayout = false;
        if (searchField != null && searchField == getFocused()) {
            focusKey = "search_input";
        }
        buttons.forEach((key, button) -> {
            if (button == getFocused()) {
                focusKey = key;
            }
        });
        setFocused(null);
        clearChildren();
        buttons.clear();
        boolean ready = pending == null;
        boolean advanced = centerSettings.advanced();
        if (advanced && lifeFilterSupported) {
            addLifeFilter(ready);
        }
        if (searchField != null) {
            addDrawableChild(searchField);
            button("search", label("search"), null, detailsX + detailsWidth - SEARCH_BUTTON_WIDTH, top + SEARCH_Y,
                    SEARCH_BUTTON_WIDTH, ready, () -> search(appliedSearch.filter(), appliedSearch.scope()));
        }
        if (advanced && publicCatalog) {
            addCatalogScope(ready);
            addCatalogOrder(ready);
            addFavoriteControls(ready);
        } else if (advanced && lifeFilterSupported) {
            addDimensionFilter(ready);
        }
        if (view != null) {
            addCards(ready);
        }
        var details = selected();
        if (details != null) {
            addSelectedControls(details, ready);
        }
        int footerY = top + 204;
        int right = left + panelWidth - 10;
        button("hud_settings", Text.translatable("screen.boryansk.hud.title"), null,
                right - HUD_OPTIONS_WIDTH, top + 3, HUD_OPTIONS_WIDTH, ready,
                () -> client.setScreen(new BoryaHudSettingsScreen(this, hudSettings)));
        button("view_mode", label(advanced ? "mode.advanced" : "mode.simple"),
                label(advanced ? "mode.to_simple" : "mode.to_advanced"),
                right - HUD_OPTIONS_WIDTH - VIEW_MODE_WIDTH - 6, top + 3, VIEW_MODE_WIDTH, ready, this::switchMode);
        if (publicCatalogSupported) {
            button("catalog", label(publicCatalog ? "mine" : "open_catalog"), null,
                    left + 10, footerY, Math.min(listWidth, panelWidth - 176), ready, this::switchCatalog);
        }
        button("refresh", label("refresh"), null, right - 150, footerY, 74, ready, this::refresh);
        button("close", Text.translatable("gui.done"), null, right - 70, footerY, 70, true, this::close);
        var focused = buttons.get(focusKey);
        if (searchField != null && "search_input".equals(focusKey)) {
            setInitialFocus(searchField);
        } else if (focused != null && focused.active) {
            setInitialFocus(focused);
        }
    }

    private void switchMode() {
        boolean advanced = !centerSettings.advanced();
        if (!centerSettings.save(advanced)) {
            status = label("mode.save_failed");
            needsLayout = true;
            return;
        }
        if (!advanced) {
            var simple = new SearchCriteria(appliedSearch.query(), LifeFilter.ALL, CatalogScope.ALL,
                    NameOrder.ASCENDING, false, DimensionScope.ALL);
            if (!simple.equals(appliedSearch)) {
                appliedSearch = simple;
                view = null;
                request(0, Action.VIEW, null, null, simple);
            }
        }
        needsLayout = true;
    }

    private void addLifeFilter(boolean ready) {
        var widget = CyclingButtonWidget.<LifeFilter>builder(filter ->
                label("filter." + filter.name().toLowerCase(Locale.ROOT)))
                .values(LifeFilter.values())
                .initially(appliedSearch.filter())
                .omitKeyText()
                .tooltip(filter -> Tooltip.of(label(filter == LifeFilter.NEEDS_HELP
                        ? "filter.needs_help_hint" : "filter_hint")))
                .build(left + 10, top + SEARCH_Y, listWidth, 19, label("filter"),
                        (button, filter) -> search(filter, appliedSearch.scope()));
        widget.active = ready;
        buttons.put("life_filter", addDrawableChild(widget));
    }

    private void addCatalogScope(boolean ready) {
        var widget = CyclingButtonWidget.<CatalogScope>builder(scope ->
                label(scope == CatalogScope.ALL ? "catalog_all" : "catalog_unowned"))
                .values(CatalogScope.values())
                .initially(appliedSearch.scope())
                .omitKeyText()
                .tooltip(scope -> Tooltip.of(label("catalog_scope_hint")))
                .build(left + 10, top + 52, listWidth, 19, label("catalog_scope"),
                        (button, scope) -> search(appliedSearch.filter(), scope));
        widget.active = ready;
        buttons.put("catalog_scope", addDrawableChild(widget));
    }

    private void addDimensionFilter(boolean ready) {
        var widget = CyclingButtonWidget.<DimensionScope>builder(dimension ->
                label("dimension." + dimension.name().toLowerCase(Locale.ROOT)))
                .values(DimensionScope.values())
                .initially(appliedSearch.dimension())
                .omitKeyText()
                .tooltip(dimension -> Tooltip.of(label("dimension.filter_hint")))
                .build(left + 10, top + 52, listWidth, 19, label("dimension.filter"), (button, dimension) -> {
                    var search = new SearchCriteria(searchText(), appliedSearch.filter(), CatalogScope.ALL,
                            appliedSearch.order(), false, dimension);
                    request(0, Action.VIEW, null, null, search);
                });
        widget.active = ready;
        buttons.put("dimension_filter", addDrawableChild(widget));
    }

    private void search(LifeFilter filter, CatalogScope scope) {
        search(filter, scope, appliedSearch.order());
    }

    private void search(LifeFilter filter, CatalogScope scope, NameOrder order) {
        request(0, Action.VIEW, null, null,
                new SearchCriteria(searchText(), filter, scope, order, appliedSearch.favoritesOnly(),
                        appliedSearch.dimension()));
    }

    private void addCatalogOrder(boolean ready) {
        var widget = CyclingButtonWidget.<NameOrder>builder(order ->
                label(order == NameOrder.ASCENDING ? "catalog_sort_ascending" : "catalog_sort_descending"))
                .values(NameOrder.values())
                .initially(appliedSearch.order())
                .omitKeyText()
                .tooltip(order -> Tooltip.of(label("catalog_sort_hint")))
                .build(detailsX, top + 52, (detailsWidth - 6) / 2, 19, label("catalog_sort"),
                        (button, order) -> search(appliedSearch.filter(), appliedSearch.scope(), order));
        widget.active = ready;
        buttons.put("catalog_sort", addDrawableChild(widget));
    }

    private void addFavoriteControls(boolean ready) {
        int split = (detailsWidth - 6) / 2;
        var filterLabel = label(appliedSearch.favoritesOnly() ? "favorites.enabled" : "favorites.filter");
        button("favorites_filter", filterLabel, label("favorites.filter_hint"), detailsX + split + 6, top + 52,
                detailsWidth - split - 6, ready, this::switchFavorites);
        var inspected = inspectedCard();
        if (inspected != null && ClientPlayNetworking.canSend(FavoriteRequest.ID)) {
            var action = label(visibleFavorites.contains(inspected.id()) ? "favorites.remove" : "favorites.add");
            button("favorite", action, null, detailsX, top + 113, detailsWidth, ready,
                    () -> changeFavorite(inspected.id()));
        }
    }

    private void switchFavorites() {
        var search = new SearchCriteria(searchText(), appliedSearch.filter(), appliedSearch.scope(),
                appliedSearch.order(), !appliedSearch.favoritesOnly(), appliedSearch.dimension());
        request(0, Action.VIEW, null, null, search);
    }

    private void changeFavorite(UUID id) {
        if (pending != null) {
            return;
        }
        var ticket = UUID.randomUUID();
        var request = new FavoriteRequest(catalogRequest(ticket, page(), appliedSearch), id,
                !visibleFavorites.contains(id));
        send(ticket, request, appliedSearch, null);
    }

    private void refresh() {
        var search = new SearchCriteria(searchText(), appliedSearch.filter(), appliedSearch.scope(),
                appliedSearch.order(), appliedSearch.favoritesOnly(), appliedSearch.dimension());
        request(search.equals(appliedSearch) ? page() : 0, Action.VIEW, null, null, search);
    }

    private String searchText() {
        return searchField == null ? "" : searchField.getText().strip();
    }

    private void switchCatalog() {
        if (pending != null) {
            return;
        }
        publicCatalog = !publicCatalog;
        appliedSearch = new SearchCriteria(appliedSearch.query(), appliedSearch.filter(), CatalogScope.ALL,
                appliedSearch.order(), false, appliedSearch.dimension());
        visibleFavorites = Set.of();
        view = null;
        inspectedId = null;
        skillPage = 0;
        refresh();
    }

    private void addCards(boolean ready) {
        int x = left + 10;
        int y = cardListTop();
        UUID selected = publicCatalog ? inspectedId : selectedId();
        var display = hudSettings.current().displayId();
        for (Card card : view.cards()) {
            String uuid = card.id().toString();
            var idLabel = display.label(card.id());
            String visibleId = display == BoryaDisplayId.UUID ? BoryaDisplayId.shortUuid(card.id()) : idLabel.getString();
            String mark = card.id().equals(selected) ? "» " : "";
            if (visibleFavorites.contains(card.id())) {
                mark += "★ ";
            }
            String separator = " · ";
            int available = listWidth - 8 - textRenderer.getWidth(mark);
            int nameWidth = visibleId.isEmpty() ? available
                    : Math.max(available / 2, available - textRenderer.getWidth(separator + visibleId));
            String name = trim(card.name(), nameWidth);
            int idWidth = available - textRenderer.getWidth(name + separator);
            String suffix = visibleId.isEmpty() ? "" : separator + trim(visibleId, idWidth);
            Text tooltip = visibleId.isEmpty() ? Text.literal(card.name())
                    : Text.literal(card.name() + "\n").append(idLabel);
            button(uuid, Text.literal(mark + name + suffix), tooltip,
                    x, y, listWidth, ready, () -> selectCard(card.id()));
            y += 22;
        }
        int navY = companionNavY();
        int current = page();
        button("companion_previous", Text.literal("‹"), label("previous"), x, navY, 20, ready && current > 0,
                () -> request(current - 1, Action.VIEW, null, null));
        button("companion_next", Text.literal("›"), label("next"), x + listWidth - 20, navY, 20,
                ready && view.hasNext(), () -> request(current + 1, Action.VIEW, null, null));
    }

    private void selectCard(UUID id) {
        if (publicCatalog) {
            inspectedId = id;
            needsLayout = true;
        } else {
            request(page(), Action.SELECT, id, null);
        }
    }

    private void addSkills(Details details, boolean ready) {
        int first = skillPage * SKILLS_PER_PAGE;
        int last = Math.min(first + SKILLS_PER_PAGE, details.skills().size());
        int y = top + 121;
        for (Skill skill : details.skills().subList(first, last)) {
            var name = Text.translatableWithFallback("skill.boryansk." + skill.id(), skill.id());
            var title = skill.unlocked() ? label("skill.unlocked", name) : label("skill.price", name, skill.cost());
            boolean alive = details.status() == CompanionLives.Status.ALIVE;
            boolean affordable = skill.cost() <= details.points();
            var reason = skill.unlocked() ? label("result.already_unlocked")
                    : !alive ? label("result.inactive")
                    : !affordable ? label("result.insufficient_points") : label("skill.purchase");
            var tooltip = title.copy().append("\n").append(reason);
            button("skill_" + skill.id(), title, tooltip, detailsX, y, detailsWidth,
                    ready && !skill.unlocked() && alive && affordable,
                    () -> request(page(), Action.BUY, details.card().id(), skill.id()));
            y += 22;
        }
        if (lastSkillPage(details) > 0) {
            int navY = top + SKILL_NAV_Y;
            int current = skillPage;
            button("skill_previous", Text.literal("‹"), label("skill.previous"), detailsX, navY, 20,
                    ready && current > 0, () -> changeSkillPage(current - 1));
            button("skill_next", Text.literal("›"), label("skill.next"), detailsX + detailsWidth - 20, navY, 20,
                    ready && current < lastSkillPage(details), () -> changeSkillPage(current + 1));
        }
    }

    void refreshProfile() {
        profileRefreshAt = Util.getMeasuringTimeMs() + 250;
    }

    private void addSelectedControls(Details details, boolean ready) {
        if (profileSupported) {
            var card = details.card();
            button("profile", Text.translatable("screen.boryansk.profile.title"), null,
                    detailsX + detailsWidth - PROFILE_BUTTON_WIDTH, top + 87, PROFILE_BUTTON_WIDTH, ready,
                    () -> client.setScreen(new BoryaProfileScreen(this, card.id(), card.name(), hudSettings.current().displayId())));
        }
        if (quickActionsSupported) {
            button("quick_mode", label(showActions ? "quick.skills" : "quick.actions"), null,
                    detailsX + detailsWidth - ACTIONS_BUTTON_WIDTH, top + 52, ACTIONS_BUTTON_WIDTH,
                    ready, () -> {
                        showActions = !showActions;
                        needsLayout = true;
                    });
        }
        if (!showActions) {
            addSkills(details, ready);
            return;
        }
        var target = details.card().id();
        boolean alive = details.status() == CompanionLives.Status.ALIVE;
        int halfWidth = (detailsWidth - 6) / 2;
        button("quick_recall", label("quick.recall"), alive ? null : label("result.recall_unavailable"),
                detailsX, top + 121, detailsWidth, ready && alive, () -> requestQuickAction(target, QuickAction.RECALL));
        button("quick_stop", label("quick.stop"), null, detailsX, top + 143, halfWidth, ready,
                () -> requestQuickAction(target, QuickAction.STOP));
        button("quick_resume", label("quick.resume"), null, detailsX + halfWidth + 6, top + 143,
                detailsWidth - halfWidth - 6, ready, () -> requestQuickAction(target, QuickAction.RESUME));
    }

    private void requestQuickAction(UUID target, QuickAction action) {
        if (pending != null || publicCatalog || !target.equals(selectedId())) {
            return;
        }
        var ticket = UUID.randomUUID();
        var view = new Request(ticket, page(), Action.VIEW, Optional.empty(), Optional.empty());
        var request = new QuickActionRequest(filteredCatalogRequest(view, appliedSearch), target, action);
        send(ticket, request, appliedSearch, target);
    }

    private void changeSkillPage(int page) {
        skillPage = page;
        needsLayout = true;
    }

    private void button(String key, Text title, Text hint, int x, int y, int w, boolean active, Runnable action) {
        String fitted = trim(title.getString(), w - 6);
        var builder = ButtonWidget.builder(Text.literal(fitted), button -> action.run()).dimensions(x, y, w, 19);
        if (hint != null || !title.getString().equals(fitted)) {
            builder.tooltip(Tooltip.of(hint == null ? title : hint));
        }
        var widget = addDrawableChild(builder.build());
        widget.active = active;
        buttons.put(key, widget);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        super.renderBackground(context, mouseX, mouseY, delta);
        int right = left + panelWidth;
        context.fill(left, top, right, top + PANEL_HEIGHT, 0xF21C1918);
        context.fill(left, top, right, top + 2, 0xFF927250);
        context.fill(left + 10, top + 24, right - 10, top + 25, 0xFF57473A);
        context.fill(detailsX - 6, top + 52, detailsX - 5, top + 184, 0xFF57473A);
        draw(context, publicCatalog ? label("catalog_title") : title, left + 10, top + 9,
                panelWidth - HUD_OPTIONS_WIDTH - VIEW_MODE_WIDTH - 32, HEADING);
        if (!centerSettings.advanced() || !publicCatalog && !lifeFilterSupported) {
            draw(context, label(publicCatalog ? "catalog_all" : "mine"), left + 10, top + 34, listWidth, HEADING);
        }

        if (view != null) {
            Text pageNumber = Text.literal(Integer.toString(page() + 1));
            context.drawCenteredTextWithShadow(textRenderer, pageNumber, left + 10 + listWidth / 2,
                    companionNavY() + 5, MUTED);
            if (view.cards().isEmpty()) {
                String emptyKey = page() > 0 ? "empty_page" : appliedSearch.isFiltered(publicCatalog) ? "no_matches"
                        : publicCatalog ? "catalog_empty" : "empty";
                context.drawTextWrapped(textRenderer, label(emptyKey), left + 10, cardListTop() + 2, listWidth, MUTED);
            }
        }
        var inspected = inspectedCard();
        var details = selected();
        if (inspected != null) {
            renderCard(context, inspected);
        } else if (details != null) {
            renderDetails(context, details);
        } else if (view != null && !view.cards().isEmpty()) {
            draw(context, label("choose"), detailsX, cardPreviewTop(), detailsWidth, MUTED);
        }
        if (status != null) {
            draw(context, status, left + 10, top + 191, panelWidth - 20, HEADING);
        }
    }

    private int cardListTop() {
        return top + (hasFilterRow() ? 76 : 53);
    }

    private int companionNavY() {
        return top + (hasFilterRow() ? 165 : COMPANION_NAV_Y);
    }

    private int cardPreviewTop() {
        return top + (publicCatalog && centerSettings.advanced() ? 78 : 54);
    }

    private boolean hasFilterRow() {
        return centerSettings.advanced() && (publicCatalog || lifeFilterSupported);
    }

    private void renderCard(DrawContext context, Card card) {
        var displayName = card.symbol().isEmpty() ? card.name() : card.symbol() + " " + card.name();
        int cardY = cardPreviewTop();
        int nameWidth = !publicCatalog && quickActionsSupported ? detailsWidth - ACTIONS_BUTTON_WIDTH - 6 : detailsWidth;
        draw(context, Text.literal(displayName), detailsX, cardY, nameWidth, HEADING);
        var display = hudSettings.current().displayId();
        var id = display.label(card.id());
        if (display == BoryaDisplayId.UUID && textRenderer.getWidth(id) > detailsWidth) {
            String uuid = id.getString();
            draw(context, Text.literal(uuid.substring(0, 19)), detailsX, cardY + 17, detailsWidth, MUTED);
            draw(context, Text.literal(uuid.substring(19)), detailsX, cardY + 26, detailsWidth, MUTED);
        } else {
            draw(context, id, detailsX, cardY + 17, detailsWidth, MUTED);
        }
    }

    private void renderDetails(DrawContext context, Details details) {
        renderCard(context, details.card());
        var lives = details.lives() < 0 ? Text.literal("∞") : Text.literal(Integer.toString(details.lives()));
        int pointsWidth = profileSupported ? detailsWidth - PROFILE_BUTTON_WIDTH - 6 : detailsWidth;
        draw(context, label("points_and_lives", details.points(), lives), detailsX, top + 90, pointsWidth, BODY);
        draw(context, BoryaClient.lifeStatus(details.status()), detailsX, top + 103, detailsWidth, MUTED);
        if (!showActions && lastSkillPage(details) > 0) {
            context.drawCenteredTextWithShadow(textRenderer, Text.literal(Integer.toString(skillPage + 1)),
                    detailsX + detailsWidth / 2, top + SKILL_NAV_Y + 5, MUTED);
        }
    }

    private void draw(DrawContext context, Text text, int x, int y, int available, int color) {
        context.drawTextWithShadow(textRenderer, trim(text.getString(), available), x, y, color);
    }

    private String trim(String text, int available) {
        if (textRenderer.getWidth(text) <= available) {
            return text;
        }
        return textRenderer.trimToWidth(text, Math.max(0, available - textRenderer.getWidth("…"))) + "…";
    }

    private int page() {
        return view == null ? 0 : view.page();
    }

    private Details selected() {
        return publicCatalog || view == null ? null : view.selected().orElse(null);
    }

    private Card inspectedCard() {
        if (!publicCatalog || view == null || inspectedId == null) {
            return null;
        }
        for (Card card : view.cards()) {
            if (card.id().equals(inspectedId)) {
                return card;
            }
        }
        return null;
    }

    private UUID selectedId() {
        var details = selected();
        return details == null ? null : details.card().id();
    }

    private static int lastSkillPage(Details details) {
        return Math.max(0, (details.skills().size() - 1) / SKILLS_PER_PAGE);
    }

    private static Text label(String key, Object... args) {
        return Text.translatable("screen.boryansk.skills." + key, args);
    }

    private record SearchCriteria(String query, LifeFilter filter, CatalogScope scope, NameOrder order,
            boolean favoritesOnly, DimensionScope dimension) {
        boolean isFiltered(boolean publicCatalog) {
            return !query.isEmpty() || filter != LifeFilter.ALL
                    || (publicCatalog ? scope != CatalogScope.ALL || favoritesOnly : dimension != DimensionScope.ALL);
        }
    }
}
