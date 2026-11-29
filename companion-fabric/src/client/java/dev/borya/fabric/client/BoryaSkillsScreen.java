package dev.borya.fabric.client;

import dev.borya.companion.CompanionLives;
import dev.borya.fabric.network.CompanionMenuPackets;
import dev.borya.fabric.network.CompanionMenuPackets.Action;
import dev.borya.fabric.network.CompanionMenuPackets.Card;
import dev.borya.fabric.network.CompanionMenuPackets.CatalogRequest;
import dev.borya.fabric.network.CompanionMenuPackets.Details;
import dev.borya.fabric.network.CompanionMenuPackets.Reply;
import dev.borya.fabric.network.CompanionMenuPackets.Request;
import dev.borya.fabric.network.CompanionMenuPackets.Skill;
import dev.borya.fabric.network.CompanionMenuPackets.View;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

final class BoryaSkillsScreen extends Screen {
    private static final int PANEL_HEIGHT = 232;
    private static final int SEARCH_BUTTON_WIDTH = 60;
    private static final int SEARCH_Y = 29;
    private static final int COMPANION_NAV_Y = 151;
    private static final int SKILL_NAV_Y = 165;
    private static final int SKILLS_PER_PAGE = 2;
    private static final long REPLY_TIMEOUT_MS = 5_000;
    private static final int HEADING = 0xFFEACB97;
    private static final int BODY = 0xFFF2EDE5;
    private static final int MUTED = 0xFFC6BEB2;

    private final Map<String, ButtonWidget> buttons = new HashMap<>();
    private String focusKey;
    private TextFieldWidget searchField;
    private String viewQuery = "";
    private String submittedQuery = "";
    private View view;
    private UUID pending;
    private long sentAt;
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

    BoryaSkillsScreen() {
        super(label("title"));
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
            if (ClientPlayNetworking.canSend(CatalogRequest.ID)) {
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
            request(0, Action.VIEW, null, null, searchField.getText().strip());
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        if (pending != null && Util.getMeasuringTimeMs() - sentAt >= REPLY_TIMEOUT_MS) {
            pending = null;
            view = null;
            skillPage = 0;
            status = label("timeout");
            needsLayout = true;
        }
        if (needsLayout) {
            rebuild();
        }
    }

    private void request(int page, Action action, UUID target, String skill) {
        request(page, action, target, skill, viewQuery);
    }

    private void request(int page, Action action, UUID target, String skill, String query) {
        if (pending != null) {
            return;
        }
        if (!ClientPlayNetworking.canSend(Request.ID)
                || (!query.isEmpty() && !ClientPlayNetworking.canSend(CatalogRequest.ID))) {
            view = null;
            skillPage = 0;
            status = label("server_unavailable");
            needsLayout = true;
            return;
        }
        pending = UUID.randomUUID();
        submittedQuery = query;
        sentAt = Util.getMeasuringTimeMs();
        status = label("loading");
        needsLayout = true;
        var request = new Request(pending, page, action, Optional.ofNullable(target), Optional.ofNullable(skill));
        ClientPlayNetworking.send(query.isEmpty() ? request : new CatalogRequest(request, query));
    }

    void accept(Reply reply) {
        if (!reply.ticket().equals(pending)) {
            return;
        }
        UUID previous = selectedId();
        pending = null;
        switch (reply.result()) {
            case THROTTLED -> status = label("result.throttled");
            case WORLD_UNAVAILABLE -> {
                view = null;
                status = label("result.world_unavailable");
            }
            default -> {
                view = reply.view().orElse(null);
                viewQuery = submittedQuery;
                status = switch (reply.result()) {
                    case VIEWED, SELECTED -> null;
                    default -> label("result." + reply.result().name().toLowerCase(Locale.ROOT));
                };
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
        if (searchField != null) {
            addDrawableChild(searchField);
            button("search", label("search"), null, detailsX + detailsWidth - SEARCH_BUTTON_WIDTH, top + SEARCH_Y,
                    SEARCH_BUTTON_WIDTH, ready, () -> request(0, Action.VIEW, null, null, searchField.getText().strip()));
        }
        if (view != null) {
            addCards(ready);
        }
        var details = selected();
        if (details != null) {
            addSkills(details, ready);
        }
        int footerY = top + 204;
        int right = left + panelWidth - 10;
        button("refresh", label("refresh"), null, right - 150, footerY, 74, ready, this::refresh);
        button("close", Text.translatable("gui.done"), null, right - 70, footerY, 70, true, this::close);
        var focused = buttons.get(focusKey);
        if (searchField != null && "search_input".equals(focusKey)) {
            setInitialFocus(searchField);
        } else if (focused != null && focused.active) {
            setInitialFocus(focused);
        }
    }

    private void refresh() {
        String query = searchField == null ? "" : searchField.getText().strip();
        request(query.equals(viewQuery) ? page() : 0, Action.VIEW, null, null, query);
    }

    private void addCards(boolean ready) {
        int x = left + 10;
        int y = top + 53;
        UUID selected = selectedId();
        for (Card card : view.cards()) {
            String uuid = card.id().toString();
            String suffix = " · " + uuid.substring(uuid.length() - 8);
            String mark = card.id().equals(selected) ? "» " : "";
            String name = trim(card.name(), listWidth - 8 - textRenderer.getWidth(mark + suffix));
            button(uuid, Text.literal(mark + name + suffix), Text.literal(card.name() + "\n" + uuid),
                    x, y, listWidth, ready, () -> request(page(), Action.SELECT, card.id(), null));
            y += 22;
        }
        int navY = top + COMPANION_NAV_Y;
        int current = page();
        button("companion_previous", Text.literal("‹"), label("previous"), x, navY, 20, ready && current > 0,
                () -> request(current - 1, Action.VIEW, null, null));
        button("companion_next", Text.literal("›"), label("next"), x + listWidth - 20, navY, 20,
                ready && view.hasNext(), () -> request(current + 1, Action.VIEW, null, null));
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
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        int right = left + panelWidth;
        context.fill(left, top, right, top + PANEL_HEIGHT, 0xF21C1918);
        context.fill(left, top, right, top + 2, 0xFF927250);
        context.fill(left + 10, top + 23, right - 10, top + 24, 0xFF57473A);
        context.fill(detailsX - 6, top + 52, detailsX - 5, top + 184, 0xFF57473A);
        draw(context, title, left + 10, top + 9, panelWidth - 20, HEADING);
        draw(context, label("mine"), left + 10, top + 34, listWidth, HEADING);

        if (view != null) {
            Text pageNumber = Text.literal(Integer.toString(page() + 1));
            context.drawCenteredTextWithShadow(textRenderer, pageNumber, left + 10 + listWidth / 2,
                    top + COMPANION_NAV_Y + 5, MUTED);
            if (view.cards().isEmpty()) {
                String emptyKey = page() > 0 ? "empty_page" : viewQuery.isEmpty() ? "empty" : "no_matches";
                context.drawTextWrapped(textRenderer, label(emptyKey), left + 10, top + 55, listWidth, MUTED);
            }
        }
        var details = selected();
        if (details != null) {
            renderDetails(context, details);
        } else if (view != null && !view.cards().isEmpty()) {
            draw(context, label("choose"), detailsX, top + 54, detailsWidth, MUTED);
        }
        if (status != null) {
            draw(context, status, left + 10, top + 191, panelWidth - 20, HEADING);
        }
        super.render(context, mouseX, mouseY, delta);
    }

    private void renderDetails(DrawContext context, Details details) {
        var card = details.card();
        var displayName = card.symbol().isEmpty() ? card.name() : card.symbol() + " " + card.name();
        draw(context, Text.literal(displayName), detailsX, top + 54, detailsWidth, HEADING);
        String uuid = card.id().toString();
        if (textRenderer.getWidth(uuid) <= detailsWidth) {
            draw(context, Text.literal(uuid), detailsX, top + 67, detailsWidth, MUTED);
        } else {
            draw(context, Text.literal(uuid.substring(0, 19)), detailsX, top + 65, detailsWidth, MUTED);
            draw(context, Text.literal(uuid.substring(19)), detailsX, top + 75, detailsWidth, MUTED);
        }
        var lives = details.lives() < 0 ? Text.literal("∞") : Text.literal(Integer.toString(details.lives()));
        draw(context, label("points_and_lives", details.points(), lives), detailsX, top + 90, detailsWidth, BODY);
        draw(context, lifeStatus(details.status()), detailsX, top + 103, detailsWidth, MUTED);
        if (lastSkillPage(details) > 0) {
            context.drawCenteredTextWithShadow(textRenderer, Text.literal(Integer.toString(skillPage + 1)),
                    detailsX + detailsWidth / 2, top + SKILL_NAV_Y + 5, MUTED);
        }
    }

    private static Text lifeStatus(CompanionLives.Status status) {
        return Text.translatable("command.boryansk.life_" + switch (status) {
            case ALIVE -> "alive";
            case REVIVING -> "pending";
            case WAITING_FOR_ITEM -> "waiting_item";
            case WAITING_FOR_ADMIN -> "waiting_admin";
            case ARCHIVED -> "archived";
        });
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
        return view == null ? null : view.selected().orElse(null);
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
}
