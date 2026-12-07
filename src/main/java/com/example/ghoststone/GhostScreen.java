package com.example.ghoststone;

import net.minecraft.block.Block;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.Npc;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.SpawnEggItem;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The in-game menu: tabs for blocks, entities, NPCs and dropped items. */
public class GhostScreen extends Screen {
    private static final int ROW_H = 22;
    private static final int MODE_W = 90;
    private static final int[] PALETTE = {
            0xFF5555, 0xFF922B, 0xFFD43B, 0xA9E34B,
            0x51CF66, 0x38D9A9, 0x22B8CF, 0x4DABF7,
            0x4C6EF5, 0x845EF7, 0xCC5DE8, 0xF06595,
            0xFFFFFF, 0xADB5BD, 0x495057, 0xA0522D
    };
    private static final int[] CHUNK_RANGES = {2, 3, 4, 6, 8, 12};
    private static final int[] BLOCK_RANGES = {16, 32, 48, 64, 96, 128};

    private record Row(String id, String namespace, String name, String nameLower, ItemStack icon) {}

    private static final class Stat {
        int count;
        double nearest = Double.MAX_VALUE;
        String name;
    }

    private enum Tab {
        BLOCKS("Blocks"), ENTITIES("Entities"), NPCS("NPCs"), ITEMS("Dropped items"), GIFTS("Hunt gifts");
        final String label;
        Tab(String label) { this.label = label; }
    }

    private enum Filter {
        ALL("All"), TRANSPARENT("Transparent"), HIGHLIGHT("Highlighted");
        final String label;
        Filter(String label) { this.label = label; }
    }

    private static List<Row> blockRows, entityRows, itemRows, giftRows;
    private static Tab tab = Tab.BLOCKS;
    private static boolean nearbyOnly = true;

    private List<Row> filtered = new ArrayList<>();
    private Filter filter = Filter.ALL;
    private String searchText = "";
    private Map<String, Stat> nearEntities = new HashMap<>();
    private Map<String, Stat> nearItems = new HashMap<>();
    private Map<String, Stat> nearGifts = new HashMap<>();
    private int nearbyTicks = 100;

    private TextFieldWidget search;
    private final ButtonWidget[] settingBtns = new ButtonWidget[4];
    private ButtonWidget filterBtn;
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

    // ------------------------------------------------------------------ data
    private static GhostConfig.Cat cat() {
        return switch (tab) {
            case BLOCKS -> GhostConfig.Cat.BLOCK;
            case ITEMS -> GhostConfig.Cat.ITEM;
            case GIFTS -> GhostConfig.Cat.GIFT;
            default -> GhostConfig.Cat.ENTITY;
        };
    }

    private static final Comparator<Row> ROW_ORDER = Comparator
            .comparing((Row r) -> !r.namespace.equals("minecraft"))
            .thenComparing(r -> r.namespace)
            .thenComparing(r -> r.id);

    private static void buildRows() {
        List<Row> rows = new ArrayList<>();
        for (Block block : Registries.BLOCK) {
            if (block.getDefaultState().isAir()) continue;
            Identifier id = Registries.BLOCK.getId(block);
            String name = block.getName().getString();
            rows.add(new Row(id.toString(), id.getNamespace(), name, name.toLowerCase(Locale.ROOT),
                    new ItemStack(block.asItem())));
        }
        rows.sort(ROW_ORDER);
        blockRows = rows;

        List<Row> ents = new ArrayList<>();
        for (EntityType<?> type : Registries.ENTITY_TYPE) {
            Identifier id = Registries.ENTITY_TYPE.getId(type);
            String name = type.getName().getString();
            SpawnEggItem egg = SpawnEggItem.forEntity(type);
            ents.add(new Row(id.toString(), id.getNamespace(), name, name.toLowerCase(Locale.ROOT),
                    egg == null ? ItemStack.EMPTY : new ItemStack(egg)));
        }
        ents.sort(ROW_ORDER);
        entityRows = ents;

        List<Row> its = new ArrayList<>();
        for (Item item : Registries.ITEM) {
            if (item == Items.AIR) continue;
            Identifier id = Registries.ITEM.getId(item);
            String name = item.getName().getString();
            its.add(new Row(id.toString(), id.getNamespace(), name, name.toLowerCase(Locale.ROOT),
                    new ItemStack(item)));
        }
        its.sort(ROW_ORDER);
        its.add(0, new Row(GhostConfig.ANY_ITEM, "ghoststone", "* Any dropped item", "any dropped item",
                new ItemStack(Items.HOPPER)));
        itemRows = its;

        giftRows = List.of(
                new Row("common", "cobblemoon", "Common gift", "common gift", ItemStack.EMPTY),
                new Row("rare", "cobblemoon", "Rare gift", "rare gift", ItemStack.EMPTY),
                new Row("legendary", "cobblemoon", "Legendary gift", "legendary gift", ItemStack.EMPTY));
    }

    private static String version() {
        return FabricLoader.getInstance().getModContainer("ghoststone")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("");
    }

    private boolean usesNearbyFilter() {
        return tab != Tab.BLOCKS && tab != Tab.GIFTS;
    }

    private Map<String, Stat> stats() {
        return switch (tab) {
            case ITEMS -> nearItems;
            case GIFTS -> nearGifts;
            default -> nearEntities;
        };
    }

    private static Stat stat(Map<String, Stat> m, String id) {
        return m.computeIfAbsent(id, k -> new Stat());
    }

    /** Count entities and dropped items around the player. */
    private void refreshNearby() {
        Map<String, Stat> ents = new HashMap<>();
        Map<String, Stat> its = new HashMap<>();
        if (client != null && client.world != null && client.player != null) {
            double range = GhostStoneClient.entityRange;
            for (Entity e : client.world.getEntities()) {
                if (e == client.player) continue;
                double d = e.distanceTo(client.player);
                if (d > range) continue;
                if (e instanceof ItemEntity ie) {
                    ItemStack stack = ie.getStack();
                    Stat s = stat(its, Registries.ITEM.getId(stack.getItem()).toString());
                    s.count += stack.getCount();
                    s.nearest = Math.min(s.nearest, d);
                } else {
                    String id = Registries.ENTITY_TYPE.getId(e.getType()).toString();
                    if (e instanceof Npc) GhostConfig.learnNpc(id);
                    Stat s = stat(ents, id);
                    s.count++;
                    s.nearest = Math.min(s.nearest, d);
                    if (s.name == null && !(e instanceof ItemFrameEntity)) {
                        if (e instanceof PlayerEntity) s.name = e.getName().getString();
                        else if (e.hasCustomName()) s.name = e.getCustomName().getString();
                    }
                }
            }
        }
        Map<String, Stat> gifts = new HashMap<>();
        if (client != null && client.player != null) {
            Vec3d me = client.player.getPos();
            for (HuntBridge.Gift g : HuntBridge.read()) {
                double d = me.distanceTo(new Vec3d(g.x(), g.y(), g.z()));
                Stat s = stat(gifts, g.tier());
                s.count++;
                s.nearest = Math.min(s.nearest, d);
            }
        }
        nearEntities = ents;
        nearItems = its;
        nearGifts = gifts;
    }

    // ------------------------------------------------------------------ setup
    @Override
    protected void init() {
        if (blockRows == null) buildRows();
        if (hiddenAtOpen == null) hiddenAtOpen = Set.copyOf(GhostConfig.hidden());
        popupOpen = false;
        refreshNearby();
        nearbyTicks = 0;

        int listW = Math.min(width - 40, 480);
        listLeft = (width - listW) / 2;
        listRight = listLeft + listW;
        listTop = 90;
        listBottom = height - 34;

        int gap = 6;
        int bw = Math.min(112, (listW - gap * 3) / 4);
        int x0 = (width - (bw * 4 + gap * 3)) / 2;

        // tabs
        Tab[] tabs = Tab.values();
        int tw = Math.min(112, (listW - gap * (tabs.length - 1)) / tabs.length);
        int tx0 = (width - (tw * tabs.length + gap * (tabs.length - 1))) / 2;
        for (int i = 0; i < tabs.length; i++) {
            Tab t = tabs[i];
            ButtonWidget b = addDrawableChild(ButtonWidget.builder(Text.literal(t.label), btn -> {
                tab = t;
                scroll = 0;
                filter = Filter.ALL;
                searchText = "";
                clearAndInit();
            }).dimensions(tx0 + (tw + gap) * i, 18, tw, 18).build());
            b.active = (t != tab);
        }

        // settings row (depends on the tab)
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            settingBtns[i] = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> onSetting(idx))
                    .dimensions(x0 + (bw + gap) * i, 40, bw, 20).build());
        }

        search = new TextFieldWidget(textRenderer, listLeft, 67, listW - 120, 18, Text.literal("Search"));
        search.setMaxLength(64);
        search.setText(searchText);
        search.setChangedListener(s -> {
            searchText = s;
            scroll = 0;
            applyFilter();
        });
        addDrawableChild(search);

        filterBtn = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
            Filter[] f = Filter.values();
            do {
                filter = f[(filter.ordinal() + 1) % f.length];
            } while (filter == Filter.TRANSPARENT && tab != Tab.BLOCKS);
            scroll = 0;
            applyFilter();
            refreshButtons();
        }).dimensions(listRight - 114, 66, 114, 20).build());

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

    private void onSetting(int idx) {
        if (tab == Tab.BLOCKS) {
            switch (idx) {
                case 0 -> GhostStoneClient.toggleGhost(client);
                case 1 -> GhostStoneClient.toggleOutlines(client);
                case 2 -> GhostStoneClient.toggleGlow(client);
                default -> GhostStoneClient.cycleGlowRange(CHUNK_RANGES);
            }
        } else {
            switch (idx) {
                case 0 -> {
                    if (tab == Tab.ITEMS) GhostStoneClient.toggleItemGlow(client);
                    else if (tab == Tab.GIFTS) GhostStoneClient.toggleGiftGlow(client);
                    else GhostStoneClient.toggleEntityGlow(client);
                }
                case 1 -> GhostStoneClient.toggleLabels(client);
                case 2 -> GhostStoneClient.cycleEntityRange(BLOCK_RANGES);
                default -> {
                    if (tab != Tab.GIFTS) {
                        nearbyOnly = !nearbyOnly;
                        scroll = 0;
                        applyFilter();
                    }
                }
            }
        }
        refreshButtons();
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    private void refreshButtons() {
        if (tab == Tab.BLOCKS) {
            settingBtns[0].setMessage(Text.literal("Invisible: " + onOff(GhostStoneClient.enabled)));
            settingBtns[1].setMessage(Text.literal("Outlines: " + onOff(GhostStoneClient.outlines)));
            settingBtns[2].setMessage(Text.literal("Glow: " + onOff(GhostStoneClient.highlights)));
            settingBtns[3].setMessage(Text.literal("Range: " + GhostStoneClient.glowChunkRadius + " chunks"));
        } else {
            boolean on = tab == Tab.ITEMS ? GhostStoneClient.itemGlow
                    : tab == Tab.GIFTS ? GhostStoneClient.giftGlow : GhostStoneClient.entityGlow;
            String what = tab == Tab.ITEMS ? "Item glow: " : tab == Tab.GIFTS ? "Gift glow: " : "Entity glow: ";
            settingBtns[0].setMessage(Text.literal(what + onOff(on)));
            settingBtns[1].setMessage(Text.literal("Name labels: " + onOff(GhostStoneClient.labels)));
            settingBtns[2].setMessage(Text.literal("Range: " + GhostStoneClient.entityRange + " m"));
            if (tab == Tab.GIFTS) {
                settingBtns[3].setMessage(Text.literal("Hunt mod: " + (HuntBridge.available() ? "found" : "missing")));
                settingBtns[3].active = false;
            } else {
                settingBtns[3].setMessage(Text.literal("Nearby only: " + onOff(nearbyOnly)));
                settingBtns[3].active = true;
            }
        }
        filterBtn.setMessage(Text.literal("Show: " + filter.label));
    }

    private List<Row> baseRows() {
        return switch (tab) {
            case BLOCKS -> blockRows;
            case ITEMS -> itemRows;
            case GIFTS -> giftRows;
            default -> entityRows;
        };
    }

    private void applyFilter() {
        String q = search == null ? "" : search.getText().trim().toLowerCase(Locale.ROOT);
        Map<String, Stat> stats = stats();
        GhostConfig.Cat cat = cat();
        List<Row> out = new ArrayList<>();
        for (Row r : baseRows()) {
            if (tab == Tab.ENTITIES && GhostConfig.isNpcId(r.id)) continue;
            if (tab == Tab.NPCS && !GhostConfig.isNpcId(r.id)) continue;
            if (usesNearbyFilter() && nearbyOnly && !r.id.equals(GhostConfig.ANY_ITEM) && !stats.containsKey(r.id)) continue;
            GhostConfig.Mode mode = GhostConfig.modeOf(cat, r.id);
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

    @Override
    public void tick() {
        super.tick();
        if (tab != Tab.BLOCKS && ++nearbyTicks >= 10) {
            nearbyTicks = 0;
            refreshNearby();
            applyFilter();
        }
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
        super.render(ctx, mx, my, delta); // background + buttons + search box

        ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Ghost Stone " + version()), width / 2, 6, 0xFFFFFF);
        if (search.getText().isEmpty() && !search.isFocused()) {
            ctx.drawTextWithShadow(textRenderer, "Search, or @modid", search.getX() + 4, search.getY() + 5, 0x707070);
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
            String msg = (usesNearbyFilter() && nearbyOnly)
                    ? "Nothing in range. Move closer or turn off \"Nearby only\"."
                    : "No matches";
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal(msg), width / 2, listTop + 20, 0xAAAAAA);
        }

        if (maxScroll() > 0) {
            int tx = listRight + 4;
            ctx.fill(tx, listTop, tx + 6, listBottom, 0x40FFFFFF);
            int th = thumbHeight();
            int ty = listTop + (int) ((long) (listHeight() - th) * scroll / maxScroll());
            ctx.fill(tx, ty, tx + 6, ty + th, draggingBar ? 0xFFFFFFFF : 0xFFAAAAAA);
        }

        GhostConfig.Cat cat = cat();
        String info = filtered.size() + " shown";
        if (tab == Tab.BLOCKS) {
            info += "   Transparent: " + GhostConfig.count(cat, GhostConfig.Mode.TRANSPARENT);
        }
        info += "   Highlighted: " + GhostConfig.count(cat, GhostConfig.Mode.HIGHLIGHT);
        ctx.drawTextWithShadow(textRenderer, info, listLeft, height - 23, 0x9A9A9A);

        if (popupOpen) drawPopup(ctx, mx, my, delta);
    }

    private String subtitle(Row r) {
        if (tab == Tab.BLOCKS) return r.id;
        Stat s = stats().get(r.id);
        if (s == null) return r.id;
        String t = r.id + "  x" + s.count + "  " + (int) s.nearest + "m";
        if (s.name != null) t += "  \"" + s.name + "\"";
        return t;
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
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(subtitle(r), textW), listLeft + 26, y + 12, 0x8A8A8A);

        GhostConfig.Cat cat = cat();
        GhostConfig.Mode mode = GhostConfig.modeOf(cat, r.id);
        int rgb = GhostConfig.colorOf(cat, r.id);

        int sx = swatchX, sy = y + 2;
        ctx.fill(sx, sy, sx + 16, sy + 16, 0xFF000000 | rgb);
        outline(ctx, sx, sy, 16, 16, mode == GhostConfig.Mode.HIGHLIGHT ? 0xFFFFFFFF : 0xFF555555);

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

        int current = GhostConfig.colorOf(cat(), popupRow.id);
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
        hexField.setText(String.format("%06X", GhostConfig.colorOf(cat(), r.id)));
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
        GhostConfig.Cat cat = cat();
        GhostConfig.setColor(cat, popupRow.id, rgb);
        // picking a colour means you want it highlighted
        if (GhostConfig.modeOf(cat, popupRow.id) != GhostConfig.Mode.HIGHLIGHT) {
            GhostConfig.setMode(cat, popupRow.id, GhostConfig.Mode.HIGHLIGHT);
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
        GhostConfig.Cat cat = cat();
        GhostConfig.Mode[] vals = tab == Tab.BLOCKS
                ? GhostConfig.Mode.values()
                : new GhostConfig.Mode[]{GhostConfig.Mode.NORMAL, GhostConfig.Mode.HIGHLIGHT};
        GhostConfig.Mode now = GhostConfig.modeOf(cat, r.id);
        int idx = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i] == now) idx = i;
        GhostConfig.setMode(cat, r.id, vals[(idx + dir + vals.length) % vals.length]);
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
