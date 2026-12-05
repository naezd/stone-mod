package com.example.ghoststone;

import net.minecraft.block.Block;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The in-game block list: choose Normal / Transparent / Highlight per block and pick glow colours. */
public class GhostScreen extends Screen {
    private static final int ROW_H = 22;
    private static final int MODE_W = 90;
    private static final int[] PALETTE = {
            0xFF5555, 0xFF922B, 0xFFD43B, 0xA9E34B,
            0x51CF66, 0x38D9A9, 0x22B8CF, 0x4DABF7,
            0x4C6EF5, 0x845EF7, 0xCC5DE8, 0xF06595,
            0xFFFFFF, 0xADB5BD, 0x495057, 0xA0522D
    };
    private static final int[] RANGES = {2, 3, 4, 6, 8, 12};

    private record Row(Block block, String id, String namespace, String name, String nameLower, ItemStack icon) {}

    private enum Filter {
        ALL("All"), TRANSPARENT("Transparent"), HIGHLIGHT("Highlighted");
        final String label;
        Filter(String label) { this.label = label; }
        Filter next() { return values()[(ordinal() + 1) % values().length]; }
    }

    private static List<Row> allRows;
    private List<Row> filtered = new ArrayList<>();
    private Filter filter = Filter.ALL;

    private TextFieldWidget search;
    private ButtonWidget ghostBtn, outlineBtn, glowBtn, rangeBtn, filterBtn;
    private int listLeft, listRight, listTop, listBottom;
    private int scroll;
    private boolean draggingBar;
    private Set<Block> hiddenAtOpen;

    // colour popup
    private boolean popupOpen;
    private Row popupRow;
    private int popupX, popupY;
    private TextFieldWidget hexField;
    private ButtonWidget hexOk;

    public GhostScreen() {
        super(Text.literal("Ghost Stone"));
    }

    // ------------------------------------------------------------------ setup
    private static void buildRows() {
        List<Row> rows = new ArrayList<>();
        for (Block block : Registries.BLOCK) {
            if (block.getDefaultState().isAir()) continue;
            Identifier id = Registries.BLOCK.getId(block);
            String name = block.getName().getString();
            rows.add(new Row(block, id.toString(), id.getNamespace(), name,
                    name.toLowerCase(Locale.ROOT), new ItemStack(block.asItem())));
        }
        rows.sort(Comparator
                .comparing((Row r) -> !r.namespace.equals("minecraft"))
                .thenComparing(r -> r.namespace)
                .thenComparing(r -> r.id));
        allRows = rows;
    }

    @Override
    protected void init() {
        if (allRows == null) buildRows();
        if (hiddenAtOpen == null) hiddenAtOpen = Set.copyOf(GhostConfig.hidden());
        popupOpen = false;

        int listW = Math.min(width - 40, 480);
        listLeft = (width - listW) / 2;
        listRight = listLeft + listW;
        listTop = 78;
        listBottom = height - 34;

        int gap = 6;
        int bw = Math.min(112, (listW - gap * 3) / 4);
        int x0 = (width - (bw * 4 + gap * 3)) / 2;
        ghostBtn = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
            GhostStoneClient.toggleGhost(client);
            refreshButtons();
        }).dimensions(x0, 24, bw, 20).build());
        outlineBtn = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
            GhostStoneClient.toggleOutlines(client);
            refreshButtons();
        }).dimensions(x0 + (bw + gap), 24, bw, 20).build());
        glowBtn = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
            GhostStoneClient.toggleGlow(client);
            refreshButtons();
        }).dimensions(x0 + (bw + gap) * 2, 24, bw, 20).build());
        rangeBtn = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
            GhostStoneClient.cycleGlowRange(RANGES);
            refreshButtons();
        }).dimensions(x0 + (bw + gap) * 3, 24, bw, 20).build());

        search = new TextFieldWidget(textRenderer, listLeft, 51, listW - 120, 18, Text.literal("Search"));
        search.setMaxLength(64);
        search.setChangedListener(s -> {
            scroll = 0;
            applyFilter();
        });
        addDrawableChild(search);

        filterBtn = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
            filter = filter.next();
            scroll = 0;
            applyFilter();
            refreshButtons();
        }).dimensions(listRight - 114, 50, 114, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Done"), b -> close())
                .dimensions(width / 2 - 60, height - 28, 120, 20).build());

        hexField = new TextFieldWidget(textRenderer, 0, 0, 72, 18, Text.literal("Hex"));
        hexField.setMaxLength(7);
        hexField.visible = false;
        hexOk = ButtonWidget.builder(Text.literal("OK"), b -> applyHex()).dimensions(0, 0, 44, 20).build();
        hexOk.visible = false;
        hexOk.active = false;

        applyFilter();
        refreshButtons();
    }

    private void refreshButtons() {
        ghostBtn.setMessage(Text.literal("Invisible: " + (GhostStoneClient.enabled ? "ON" : "OFF")));
        outlineBtn.setMessage(Text.literal("Outlines: " + (GhostStoneClient.outlines ? "ON" : "OFF")));
        glowBtn.setMessage(Text.literal("Glow: " + (GhostStoneClient.highlights ? "ON" : "OFF")));
        rangeBtn.setMessage(Text.literal("Range: " + GhostStoneClient.glowChunkRadius + " ch"));
        filterBtn.setMessage(Text.literal("Show: " + filter.label));
    }

    private void applyFilter() {
        String q = search == null ? "" : search.getText().trim().toLowerCase(Locale.ROOT);
        List<Row> out = new ArrayList<>();
        for (Row r : allRows) {
            GhostConfig.Mode mode = GhostConfig.modeOf(r.id);
            if (filter == Filter.TRANSPARENT && mode != GhostConfig.Mode.TRANSPARENT) continue;
            if (filter == Filter.HIGHLIGHT && mode != GhostConfig.Mode.HIGHLIGHT) continue;
            if (!q.isEmpty()) {
                if (q.startsWith("@")) {
                    if (!r.namespace.contains(q.substring(1))) continue;
                } else if (!r.id.contains(q) && !r.nameLower.contains(q)) {
                    continue;
                }
            }
            out.add(r);
        }
        filtered = out;
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    // ------------------------------------------------------------------ geometry
    private int listHeight() { return listBottom - listTop; }
    private int maxScroll() { return Math.max(0, filtered.size() * ROW_H - listHeight()); }

    private int thumbHeight() {
        int content = Math.max(1, filtered.size() * ROW_H);
        return Math.max(20, listHeight() * listHeight() / content);
    }

    private int modeX() { return listRight - MODE_W - 6; }

    private void dragBarTo(double my) {
        int th = thumbHeight();
        int track = listHeight() - th;
        if (track <= 0) return;
        double ratio = (my - listTop - th / 2.0) / track;
        scroll = (int) Math.max(0, Math.min(maxScroll(), ratio * maxScroll()));
    }

    // ------------------------------------------------------------------ rendering
    private static void outline(DrawContext c, int x, int y, int w, int h, int color) {
        c.fill(x, y, x + w, y + 1, color);
        c.fill(x, y + h - 1, x + w, y + h, color);
        c.fill(x, y, x + 1, y + h, color);
        c.fill(x + w - 1, y, x + w, y + h, color);
    }

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        super.render(ctx, mx, my, delta); // draws background + buttons + search box

        ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Ghost Stone"), width / 2, 8, 0xFFFFFF);
        if (search.getText().isEmpty() && !search.isFocused()) {
            ctx.drawTextWithShadow(textRenderer, "Search blocks, or @modid", search.getX() + 4, search.getY() + 5, 0x707070);
        }

        ctx.fill(listLeft - 2, listTop - 2, listRight + 12, listBottom + 2, 0x90000000);

        ctx.enableScissor(listLeft, listTop, listRight, listBottom);
        int first = Math.max(0, scroll / ROW_H);
        int last = Math.min(filtered.size() - 1, (scroll + listHeight()) / ROW_H);
        for (int i = first; i <= last; i++) {
            drawRow(ctx, filtered.get(i), listTop + i * ROW_H - scroll, mx, my);
        }
        ctx.disableScissor();

        if (filtered.isEmpty()) {
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("No blocks match"), width / 2, listTop + 20, 0xAAAAAA);
        }

        if (maxScroll() > 0) {
            int tx = listRight + 4;
            ctx.fill(tx, listTop, tx + 6, listBottom, 0x40FFFFFF);
            int th = thumbHeight();
            int ty = listTop + (int) ((long) (listHeight() - th) * scroll / maxScroll());
            ctx.fill(tx, ty, tx + 6, ty + th, draggingBar ? 0xFFFFFFFF : 0xFFAAAAAA);
        }

        String info = filtered.size() + " shown / " + allRows.size() + " blocks   Transparent: "
                + GhostConfig.count(GhostConfig.Mode.TRANSPARENT) + "   Highlighted: "
                + GhostConfig.count(GhostConfig.Mode.HIGHLIGHT);
        ctx.drawTextWithShadow(textRenderer, info, listLeft, height - 23, 0x9A9A9A);

        if (popupOpen) drawPopup(ctx, mx, my, delta);
    }

    private void drawRow(DrawContext ctx, Row r, int y, int mx, int my) {
        boolean hover = !popupOpen && mx >= listLeft && mx < listRight && my >= y && my < y + ROW_H - 1
                && my >= listTop && my < listBottom;
        ctx.fill(listLeft, y, listRight, y + ROW_H - 1, hover ? 0x40FFFFFF : 0x20FFFFFF);
        if (!r.icon.isEmpty()) {
            ctx.drawItem(r.icon, listLeft + 4, y + 3);
        }

        int mxBox = modeX();
        int swatchX = mxBox - 22;
        int textW = swatchX - (listLeft + 26) - 6;
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(r.name, textW), listLeft + 26, y + 2, 0xFFFFFF);
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(r.id, textW), listLeft + 26, y + 12, 0x8A8A8A);

        GhostConfig.Mode mode = GhostConfig.modeOf(r.id);
        int rgb = GhostConfig.colorOf(r.id);

        // colour swatch
        int sx = swatchX, sy = y + 2;
        ctx.fill(sx, sy, sx + 16, sy + 16, 0xFF000000 | rgb);
        outline(ctx, sx, sy, 16, 16, mode == GhostConfig.Mode.HIGHLIGHT ? 0xFFFFFFFF : 0xFF555555);

        // mode box
        int bg;
        String label;
        int fg = 0xFFFFFF;
        switch (mode) {
            case TRANSPARENT -> { bg = 0xFF2F6FDE; label = "Transparent"; }
            case HIGHLIGHT -> {
                bg = 0xFF000000 | rgb;
                label = "Highlight";
                double lum = 0.299 * ((rgb >> 16) & 255) + 0.587 * ((rgb >> 8) & 255) + 0.114 * (rgb & 255);
                fg = lum > 150 ? 0x000000 : 0xFFFFFF;
            }
            default -> { bg = 0xFF4A4A4A; label = "Normal"; }
        }
        ctx.fill(mxBox, y + 2, mxBox + MODE_W, y + 18, bg);
        outline(ctx, mxBox, y + 2, MODE_W, 16, 0xFF000000);
        ctx.drawText(textRenderer, label, mxBox + (MODE_W - textRenderer.getWidth(label)) / 2, y + 6, fg, false);
    }

    private void drawPopup(DrawContext ctx, int mx, int my, float delta) {
        ctx.fill(0, 0, width, height, 0xA0000000);
        popupX = width / 2 - 80;
        popupY = height / 2 - 95;
        int w = 160, h = 190;
        ctx.fill(popupX, popupY, popupX + w, popupY + h, 0xFF1E1E1E);
        outline(ctx, popupX, popupY, w, h, 0xFFAAAAAA);
        ctx.drawCenteredTextWithShadow(textRenderer,
                Text.literal(textRenderer.trimToWidth(popupRow.name, w - 12)), popupX + w / 2, popupY + 7, 0xFFFFFF);
        ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Highlight colour"), popupX + w / 2, popupY + 18, 0x9A9A9A);

        int current = GhostConfig.colorOf(popupRow.id);
        for (int i = 0; i < PALETTE.length; i++) {
            int cx = popupX + 20 + (i % 4) * 30;
            int cy = popupY + 32 + (i / 4) * 30;
            ctx.fill(cx + 2, cy + 2, cx + 28, cy + 28, 0xFF000000 | PALETTE[i]);
            boolean hov = mx >= cx && mx < cx + 30 && my >= cy && my < cy + 30;
            if (PALETTE[i] == current) outline(ctx, cx + 1, cy + 1, 28, 28, 0xFFFFFFFF);
            else if (hov) outline(ctx, cx + 1, cy + 1, 28, 28, 0xFFAAAAAA);
        }

        hexField.setX(popupX + 20);
        hexField.setY(popupY + 162);
        hexOk.setX(popupX + 98);
        hexOk.setY(popupY + 161);
        ctx.drawTextWithShadow(textRenderer, "#", popupX + 12, popupY + 167, 0xAAAAAA);
        hexField.render(ctx, mx, my, delta);
        hexOk.render(ctx, mx, my, delta);
    }

    // ------------------------------------------------------------------ popup logic
    private void openPopup(Row r) {
        popupRow = r;
        popupOpen = true;
        hexField.setText(String.format("%06X", GhostConfig.colorOf(r.id)));
        hexField.visible = true;
        hexField.setFocused(true);
        hexOk.visible = true;
        hexOk.active = true;
        search.setFocused(false);
    }

    private void closePopup() {
        popupOpen = false;
        popupRow = null;
        hexField.setFocused(false);
        hexField.visible = false;
        hexOk.visible = false;
        hexOk.active = false;
    }

    private void setColor(int rgb) {
        GhostConfig.setColor(popupRow.id, rgb);
        // picking a colour means you want it highlighted
        if (GhostConfig.modeOf(popupRow.id) != GhostConfig.Mode.HIGHLIGHT) {
            GhostConfig.setMode(popupRow.id, GhostConfig.Mode.HIGHLIGHT);
        }
        GhostConfig.rebuild();
        GhostStoneClient.requestRescan();
        applyFilter();
    }

    private void applyHex() {
        if (!popupOpen) return;
        String s = hexField.getText().trim();
        if (s.startsWith("#")) s = s.substring(1);
        try {
            setColor(Integer.parseInt(s, 16) & 0xFFFFFF);
            closePopup();
        } catch (NumberFormatException ignored) {
            // leave the popup open so the value can be fixed
        }
    }

    private boolean popupClick(double mx, double my, int button) {
        if (hexOk.mouseClicked(mx, my, button)) return true;
        if (hexField.mouseClicked(mx, my, button)) return true;
        for (int i = 0; i < PALETTE.length; i++) {
            int cx = popupX + 20 + (i % 4) * 30;
            int cy = popupY + 32 + (i / 4) * 30;
            if (mx >= cx && mx < cx + 30 && my >= cy && my < cy + 30) {
                setColor(PALETTE[i]);
                closePopup();
                return true;
            }
        }
        boolean inside = mx >= popupX && mx < popupX + 160 && my >= popupY && my < popupY + 190;
        if (!inside) closePopup();
        return true;
    }

    // ------------------------------------------------------------------ input
    private void cycle(Row r, int dir) {
        GhostConfig.Mode[] vals = GhostConfig.Mode.values();
        GhostConfig.Mode now = GhostConfig.modeOf(r.id);
        GhostConfig.setMode(r.id, vals[(now.ordinal() + dir + vals.length) % vals.length]);
        GhostConfig.rebuild();
        GhostStoneClient.requestRescan();
        if (filter != Filter.ALL) applyFilter();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (popupOpen) return popupClick(mx, my, button);
        if (super.mouseClicked(mx, my, button)) return true;

        if (maxScroll() > 0 && mx >= listRight + 2 && mx <= listRight + 12 && my >= listTop && my <= listBottom) {
            draggingBar = true;
            dragBarTo(my);
            return true;
        }
        if (mx >= listLeft && mx < listRight && my >= listTop && my < listBottom) {
            int idx = (int) ((my - listTop + scroll) / ROW_H);
            if (idx >= 0 && idx < filtered.size()) {
                Row r = filtered.get(idx);
                int box = modeX();
                if (mx >= box && mx < box + MODE_W) {
                    cycle(r, button == 1 ? -1 : 1);
                    return true;
                }
                if (mx >= box - 22 && mx < box - 4) {
                    openPopup(r);
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (draggingBar) {
            dragBarTo(my);
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        draggingBar = false;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double horizontal, double vertical) {
        if (popupOpen) return true;
        scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - vertical * ROW_H * 2));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (popupOpen) {
            if (keyCode == 256) { closePopup(); return true; }               // Esc
            if (keyCode == 257 || keyCode == 335) { applyHex(); return true; } // Enter
            hexField.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (popupOpen) return hexField.charTyped(chr, modifiers);
        return super.charTyped(chr, modifiers);
    }

    @Override
    public void removed() {
        GhostConfig.save();
        if (client != null && !GhostConfig.hidden().equals(hiddenAtOpen)) {
            GhostStoneClient.applyGhost(client);
        }
        super.removed();
    }
}
