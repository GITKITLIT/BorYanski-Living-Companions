package dev.borya.fabric.client;

import static dev.borya.fabric.client.BoryaApiScreen.label;

import dev.borya.fabric.BoryaCloudAdministration.Catalog;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;

final class BoryaApiCatalogScreen extends Screen {
    private final BoryaApiScreen parent;

    BoryaApiCatalogScreen(BoryaApiScreen parent) {
        super(label("catalog"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int x = width / 2 - 92;
        for (var catalog : Catalog.values()) {
            addDrawableChild(ButtonWidget.builder(label("query_" + catalog), button -> {
                client.setScreen(parent);
                parent.probe(catalog);
            }).dimensions(x, height / 2 - 45 + catalog.ordinal() * 23, 184, 20).build());
        }
        addDrawableChild(ButtonWidget.builder(label("back"), button -> close())
                .dimensions(x, height / 2 + 24, 184, 20).build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 61, 0xFFFFD28B);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override public boolean shouldPause() { return false; }
    @Override public void close() { client.setScreen(parent); }
}
