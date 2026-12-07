package com.example.ghoststone;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.entity.EntityType;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-block / per-entity / per-item settings, saved to config/ghoststone.json. */
public final class GhostConfig {
    public enum Mode { NORMAL, TRANSPARENT, HIGHLIGHT }
    public enum Cat { BLOCK, ENTITY, ITEM, GIFT }

    public static final int DEFAULT_COLOR = 0xFFD43B;
    /** Pseudo item id: "any dropped item". */
    public static final String ANY_ITEM = "ghoststone:any_item";

    private static final Set<String> NPC_WORDS = Set.of(
            "npc", "villager", "trader", "merchant", "quest", "vendor", "shopkeeper", "guard");

    public static final class Entry {
        public Mode mode = Mode.NORMAL;
        public int color = DEFAULT_COLOR;
    }

    private static final class Data {
        boolean ghost = true;
        boolean outlines = true;
        boolean glow = true;
        int glowChunks = 3;
        boolean entityGlow = true;
        boolean itemGlow = true;
        boolean labels = true;
        int entityRange = 48;
        Map<String, Entry> blocks = new LinkedHashMap<>();
        Map<String, Entry> entities = new LinkedHashMap<>();
        Map<String, Entry> items = new LinkedHashMap<>();
        Map<String, Entry> gifts = null; // null = never saved, use defaults
        boolean giftGlow = true;
        List<String> learnedNpcs = new ArrayList<>();
    }

    private static final Logger LOG = LoggerFactory.getLogger("ghoststone");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final Map<Cat, Map<String, Entry>> maps = new EnumMap<>(Cat.class);
    private static final Set<String> learnedNpcs = new LinkedHashSet<>();
    static {
        for (Cat c : Cat.values()) maps.put(c, new LinkedHashMap<>());
    }

    private static volatile Set<Block> hidden = Set.of();
    private static volatile Map<Block, Integer> glowTargets = Map.of();
    private static volatile Map<EntityType<?>, Integer> entityTargets = Map.of();
    private static volatile Map<Item, Integer> itemTargets = Map.of();
    private static volatile Integer anyItemColor = null;
    private static volatile Map<String, Integer> giftTargets = Map.of();

    private GhostConfig() {}

    // ------------------------------------------------------------ lookups used by the renderer
    public static Set<Block> hidden() { return hidden; }
    public static Map<Block, Integer> glowTargets() { return glowTargets; }
    public static Map<EntityType<?>, Integer> entityTargets() { return entityTargets; }
    public static Map<Item, Integer> itemTargets() { return itemTargets; }
    public static Integer anyItemColor() { return anyItemColor; }
    public static Map<String, Integer> giftTargets() { return giftTargets; }

    // ------------------------------------------------------------ lookups used by the menu
    public static Mode modeOf(Cat cat, String id) {
        Entry e = maps.get(cat).get(id);
        return e == null ? Mode.NORMAL : e.mode;
    }

    public static int colorOf(Cat cat, String id) {
        Entry e = maps.get(cat).get(id);
        return e == null ? DEFAULT_COLOR : e.color;
    }

    public static void setMode(Cat cat, String id, Mode mode) {
        maps.get(cat).computeIfAbsent(id, k -> new Entry()).mode = mode;
    }

    public static void setColor(Cat cat, String id, int rgb) {
        maps.get(cat).computeIfAbsent(id, k -> new Entry()).color = rgb & 0xFFFFFF;
    }

    public static int count(Cat cat, Mode mode) {
        int n = 0;
        for (Entry e : maps.get(cat).values()) if (e.mode == mode) n++;
        return n;
    }

    // ------------------------------------------------------------ NPC detection
    public static boolean isNpcId(String id) {
        if (learnedNpcs.contains(id)) return true;
        String path = id.substring(id.indexOf(':') + 1);
        List<String> tokens = Arrays.asList(path.split("_"));
        if (tokens.contains("zombie")) return false;
        for (String t : tokens) {
            if (NPC_WORDS.contains(t)) return true;
        }
        return false;
    }

    public static void learnNpc(String id) {
        learnedNpcs.add(id);
    }

    // ------------------------------------------------------------ persistence
    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("ghoststone.json");
    }

    private static void fill(Cat cat, Map<String, Entry> src) {
        if (src == null) return;
        for (Map.Entry<String, Entry> e : src.entrySet()) {
            if (e.getValue() != null && e.getValue().mode != null) {
                maps.get(cat).put(e.getKey(), e.getValue());
            }
        }
    }

    public static void load() {
        for (Map<String, Entry> m : maps.values()) m.clear();
        learnedNpcs.clear();
        Path p = file();
        boolean loaded = false;
        if (Files.exists(p)) {
            try (Reader r = Files.newBufferedReader(p)) {
                Data d = GSON.fromJson(r, Data.class);
                if (d != null) {
                    GhostStoneClient.enabled = d.ghost;
                    GhostStoneClient.outlines = d.outlines;
                    GhostStoneClient.highlights = d.glow;
                    GhostStoneClient.glowChunkRadius = Math.max(1, Math.min(12, d.glowChunks));
                    GhostStoneClient.entityGlow = d.entityGlow;
                    GhostStoneClient.itemGlow = d.itemGlow;
                    GhostStoneClient.labels = d.labels;
                    GhostStoneClient.giftGlow = d.giftGlow;
                    GhostStoneClient.entityRange = Math.max(8, Math.min(256, d.entityRange));
                    fill(Cat.BLOCK, d.blocks);
                    fill(Cat.ENTITY, d.entities);
                    fill(Cat.ITEM, d.items);
                    if (d.gifts == null) giftDefaults();
                    else fill(Cat.GIFT, d.gifts);
                    if (d.learnedNpcs != null) learnedNpcs.addAll(d.learnedNpcs);
                    loaded = true;
                }
            } catch (Exception ex) {
                LOG.warn("Could not read ghoststone.json, using defaults", ex);
            }
        }
        if (!loaded) {
            defaults();
        }
        rebuild();
    }

    private static void defaults() {
        for (String id : new String[]{
                "minecraft:stone", "minecraft:deepslate", "minecraft:granite", "minecraft:diorite",
                "minecraft:andesite", "minecraft:netherrack", "minecraft:magma_block", "minecraft:blackstone",
                "minecraft:tuff", "minecraft:gravel", "minecraft:sand",
                "minecraft:polished_blackstone_bricks", "minecraft:soul_sand"}) {
            setMode(Cat.BLOCK, id, Mode.TRANSPARENT);
        }
        highlightDefault("minecraft:chest", 0xFFD43B);
        highlightDefault("minecraft:trapped_chest", 0xFF6B6B);
        highlightDefault("minecraft:barrel", 0xFF922B);
        highlightDefault("cobblemoon:christmas_bells", 0x38D9A9);
        giftDefaults();
    }

    private static void giftDefaults() {
        setMode(Cat.GIFT, "common", Mode.HIGHLIGHT);
        setColor(Cat.GIFT, "common", 0x51CF66);
        setMode(Cat.GIFT, "rare", Mode.HIGHLIGHT);
        setColor(Cat.GIFT, "rare", 0x4DABF7);
        setMode(Cat.GIFT, "legendary", Mode.HIGHLIGHT);
        setColor(Cat.GIFT, "legendary", 0xFFD43B);
    }

    private static void highlightDefault(String id, int rgb) {
        setMode(Cat.BLOCK, id, Mode.HIGHLIGHT);
        setColor(Cat.BLOCK, id, rgb);
    }

    private static Map<String, Entry> nonDefault(Cat cat) {
        Map<String, Entry> out = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : maps.get(cat).entrySet()) {
            Entry v = e.getValue();
            if (v.mode != Mode.NORMAL || v.color != DEFAULT_COLOR) out.put(e.getKey(), v);
        }
        return out;
    }

    public static void save() {
        Data d = new Data();
        d.ghost = GhostStoneClient.enabled;
        d.outlines = GhostStoneClient.outlines;
        d.glow = GhostStoneClient.highlights;
        d.glowChunks = GhostStoneClient.glowChunkRadius;
        d.entityGlow = GhostStoneClient.entityGlow;
        d.itemGlow = GhostStoneClient.itemGlow;
        d.labels = GhostStoneClient.labels;
        d.giftGlow = GhostStoneClient.giftGlow;
        d.entityRange = GhostStoneClient.entityRange;
        d.blocks = nonDefault(Cat.BLOCK);
        d.entities = nonDefault(Cat.ENTITY);
        d.items = nonDefault(Cat.ITEM);
        d.gifts = nonDefault(Cat.GIFT);
        d.learnedNpcs = new ArrayList<>(learnedNpcs);
        try (Writer w = Files.newBufferedWriter(file())) {
            GSON.toJson(d, w);
        } catch (Exception ex) {
            LOG.warn("Could not save ghoststone.json", ex);
        }
    }

    /** Turn the saved ids into fast lookups. Call after any change. */
    public static void rebuild() {
        Set<Block> h = new HashSet<>();
        Map<Block, Integer> g = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : maps.get(Cat.BLOCK).entrySet()) {
            Identifier id = Identifier.tryParse(e.getKey());
            if (id == null) continue;
            Block block = Registries.BLOCK.getOrEmpty(id).orElse(null);
            if (block == null) continue; // mod not installed
            Entry v = e.getValue();
            if (v.mode == Mode.TRANSPARENT) h.add(block);
            else if (v.mode == Mode.HIGHLIGHT) g.put(block, v.color);
        }
        hidden = h;
        glowTargets = g;

        Map<EntityType<?>, Integer> et = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : maps.get(Cat.ENTITY).entrySet()) {
            Identifier id = Identifier.tryParse(e.getKey());
            if (id == null || e.getValue().mode != Mode.HIGHLIGHT) continue;
            Registries.ENTITY_TYPE.getOrEmpty(id).ifPresent(t -> et.put(t, e.getValue().color));
        }
        entityTargets = et;

        Map<Item, Integer> it = new LinkedHashMap<>();
        Integer any = null;
        for (Map.Entry<String, Entry> e : maps.get(Cat.ITEM).entrySet()) {
            if (e.getValue().mode != Mode.HIGHLIGHT) continue;
            if (e.getKey().equals(ANY_ITEM)) {
                any = e.getValue().color;
                continue;
            }
            Identifier id = Identifier.tryParse(e.getKey());
            if (id == null) continue;
            Registries.ITEM.getOrEmpty(id).ifPresent(t -> it.put(t, e.getValue().color));
        }
        itemTargets = it;
        anyItemColor = any;

        Map<String, Integer> gt = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : maps.get(Cat.GIFT).entrySet()) {
            if (e.getValue().mode == Mode.HIGHLIGHT) gt.put(e.getKey(), e.getValue().color);
        }
        giftTargets = gt;
    }
}
