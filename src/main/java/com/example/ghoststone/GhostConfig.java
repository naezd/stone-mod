package com.example.ghoststone;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Per-block settings, saved to config/ghoststone.json. */
public final class GhostConfig {
    public enum Mode { NORMAL, TRANSPARENT, HIGHLIGHT }

    public static final int DEFAULT_COLOR = 0xFFD43B;

    public static final class Entry {
        public Mode mode = Mode.NORMAL;
        public int color = DEFAULT_COLOR;
    }

    private static final class Data {
        boolean ghost = true;
        boolean outlines = true;
        boolean glow = true;
        int glowChunks = 3;
        Map<String, Entry> blocks = new LinkedHashMap<>();
    }

    private static final Logger LOG = LoggerFactory.getLogger("ghoststone");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final Map<String, Entry> entries = new LinkedHashMap<>();
    private static volatile Set<Block> hidden = Set.of();
    private static volatile Map<Block, Integer> glowTargets = Map.of();

    private GhostConfig() {}

    // ------------------------------------------------------------ lookups used by the renderer
    public static Set<Block> hidden() { return hidden; }
    public static Map<Block, Integer> glowTargets() { return glowTargets; }

    // ------------------------------------------------------------ lookups used by the menu
    public static Mode modeOf(String id) {
        Entry e = entries.get(id);
        return e == null ? Mode.NORMAL : e.mode;
    }

    public static int colorOf(String id) {
        Entry e = entries.get(id);
        return e == null ? DEFAULT_COLOR : e.color;
    }

    public static void setMode(String id, Mode mode) {
        entries.computeIfAbsent(id, k -> new Entry()).mode = mode;
    }

    public static void setColor(String id, int rgb) {
        entries.computeIfAbsent(id, k -> new Entry()).color = rgb & 0xFFFFFF;
    }

    public static int count(Mode mode) {
        int n = 0;
        for (Entry e : entries.values()) if (e.mode == mode) n++;
        return n;
    }

    // ------------------------------------------------------------ persistence
    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("ghoststone.json");
    }

    public static void load() {
        entries.clear();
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
                    if (d.blocks != null) {
                        for (Map.Entry<String, Entry> e : d.blocks.entrySet()) {
                            if (e.getValue() != null && e.getValue().mode != null) {
                                entries.put(e.getKey(), e.getValue());
                            }
                        }
                    }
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
            setMode(id, Mode.TRANSPARENT);
        }
        highlightDefault("minecraft:chest", 0xFFD43B);
        highlightDefault("minecraft:trapped_chest", 0xFF6B6B);
        highlightDefault("minecraft:barrel", 0xFF922B);
        highlightDefault("cobblemoon:christmas_bells", 0x38D9A9);
    }

    private static void highlightDefault(String id, int rgb) {
        setMode(id, Mode.HIGHLIGHT);
        setColor(id, rgb);
    }

    public static void save() {
        Data d = new Data();
        d.ghost = GhostStoneClient.enabled;
        d.outlines = GhostStoneClient.outlines;
        d.glow = GhostStoneClient.highlights;
        d.glowChunks = GhostStoneClient.glowChunkRadius;
        for (Map.Entry<String, Entry> e : entries.entrySet()) {
            Entry v = e.getValue();
            if (v.mode != Mode.NORMAL || v.color != DEFAULT_COLOR) {
                d.blocks.put(e.getKey(), v);
            }
        }
        try (Writer w = Files.newBufferedWriter(file())) {
            GSON.toJson(d, w);
        } catch (Exception ex) {
            LOG.warn("Could not save ghoststone.json", ex);
        }
    }

    /** Turn the saved ids into fast Block lookups. Call after any change. */
    public static void rebuild() {
        Set<Block> h = new HashSet<>();
        Map<Block, Integer> g = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : entries.entrySet()) {
            Identifier id = Identifier.tryParse(e.getKey());
            if (id == null) continue;
            Block block = Registries.BLOCK.getOrEmpty(id).orElse(null);
            if (block == null) continue; // mod not installed
            Entry v = e.getValue();
            if (v.mode == Mode.TRANSPARENT) {
                h.add(block);
            } else if (v.mode == Mode.HIGHLIGHT) {
                g.put(block, v.color);
            }
        }
        hidden = h;
        glowTargets = g;
    }
}
