package com.example.ghoststone;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class GhostStoneClient implements ClientModInitializer {
    // Shared state (also saved by GhostConfig)
    public static volatile boolean enabled = true;
    public static volatile boolean outlines = true;
    public static volatile boolean highlights = true;
    public static volatile int glowChunkRadius = 3;
    public static volatile boolean entityGlow = true;
    public static volatile boolean itemGlow = true;
    public static volatile boolean labels = true;
    public static volatile boolean giftGlow = true;
    public static volatile int entityRange = 48;

    // Settings
    private static final int RADIUS = 10;            // outline radius around you (blocks)
    private static final int MAX_OUTLINES = 8000;
    private static final int RESCAN_TICKS = 10;
    private static final float LINE_R = 0.85f, LINE_G = 0.85f, LINE_B = 0.85f, LINE_A = 0.55f;
    private static final int GLOW_SCAN_TICKS = 20;
    private static final int MAX_GLOWS = 4000;
    private static final int MAX_ENTITY_GLOWS = 400;
    private static final int MAX_LABELS = 80;

    /** A glowing box in world coordinates. */
    private record Glow(double x0, double y0, double z0, double x1, double y1, double z1, int rgb) {}
    private record Label(Text text, double x, double y, double z, double dist, int rgb) {}

    private static volatile List<BlockPos> outlineBlocks = List.of();
    private static volatile List<Glow> blockGlows = List.of();
    private static int outlineTicks = 0;
    private static int glowTicks = 0;

    /** Used by the render mixins. Must stay fast. */
    public static boolean isHidden(BlockState state) {
        Set<Block> h = GhostConfig.hidden();
        return !h.isEmpty() && h.contains(state.getBlock());
    }

    private static KeyBinding toggleKey, outlineKey, highlightKey, entityKey, menuKey;

    @Override
    public void onInitializeClient() {
        GhostConfig.load();
        org.slf4j.LoggerFactory.getLogger("ghoststone").info("Ghost Stone loaded (hunt gifts support: {})", HuntBridge.available() ? "CobbleMoon found" : "CobbleMoon not found yet");
        // Mods register their content during startup, so resolve the saved ids again once everything is loaded.
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> GhostConfig.rebuild());

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.ghoststone"));
        outlineKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.outlines", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "category.ghoststone"));
        highlightKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.highlight", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_J, "category.ghoststone"));
        entityKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.entities", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_L, "category.ghoststone"));
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.menu", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "category.ghoststone"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) toggleGhost(client);
            while (outlineKey.wasPressed()) toggleOutlines(client);
            while (highlightKey.wasPressed()) toggleGlow(client);
            while (entityKey.wasPressed()) toggleEntitiesAndItems(client);
            while (menuKey.wasPressed()) {
                if (client.player != null && client.currentScreen == null) {
                    client.setScreen(new GhostScreen());
                }
            }

            if (client.world != null) {
                // Don't skip chunks enclosed by solid blocks while some blocks are invisible.
                client.chunkCullingEnabled = !(enabled && !GhostConfig.hidden().isEmpty());
            }
            if (enabled && outlines && ++outlineTicks >= RESCAN_TICKS) {
                outlineTicks = 0;
                rescanOutlines(client);
            }
            if (highlights && ++glowTicks >= GLOW_SCAN_TICKS) {
                glowTicks = 0;
                rescanGlows(client);
            }
        });

        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            MatrixStack matrices = context.matrixStack();
            VertexConsumerProvider consumers = context.consumers();
            if (matrices == null) return;
            MinecraftClient mc = MinecraftClient.getInstance();
            Camera camera = context.camera();
            Vec3d cam = camera.getPos();

            // 1) outlines of invisible blocks (normal depth test)
            List<BlockPos> list = outlineBlocks;
            if (enabled && outlines && !list.isEmpty() && consumers != null) {
                VertexConsumer lines = consumers.getBuffer(RenderLayer.getLines());
                matrices.push();
                matrices.translate(-cam.x, -cam.y, -cam.z);
                for (BlockPos p : list) {
                    WorldRenderer.drawBox(matrices, lines,
                            p.getX(), p.getY(), p.getZ(), p.getX() + 1, p.getY() + 1, p.getZ() + 1,
                            LINE_R, LINE_G, LINE_B, LINE_A);
                }
                matrices.pop();
                if (consumers instanceof VertexConsumerProvider.Immediate immediate) {
                    immediate.draw(RenderLayer.getLines());
                }
            }

            // 2) glowing blocks, entities and dropped items (drawn through walls)
            List<Glow> boxes = new ArrayList<>();
            List<Label> texts = new ArrayList<>();
            if (highlights) boxes.addAll(blockGlows);
            collectEntities(mc, cam, boxes, texts);
            if (!boxes.isEmpty()) drawGlows(matrices, cam, boxes);
            if (!texts.isEmpty()) drawLabels(matrices, cam, camera, mc, texts);
        });
    }

    // ------------------------------------------------------------------ actions (keys and menu)
    public static void toggleGhost(MinecraftClient client) {
        enabled = !enabled;
        applyGhost(client);
        GhostConfig.save();
        message(client, "Invisible blocks: " + (enabled ? "ON" : "OFF"));
    }

    public static void toggleOutlines(MinecraftClient client) {
        outlines = !outlines;
        GhostConfig.save();
        message(client, "Block outlines: " + (outlines ? "ON" : "OFF"));
    }

    public static void toggleGlow(MinecraftClient client) {
        highlights = !highlights;
        glowTicks = GLOW_SCAN_TICKS;
        if (!highlights) blockGlows = List.of();
        GhostConfig.save();
        message(client, "Block glow: " + (highlights ? "ON" : "OFF"));
    }

    public static void toggleEntityGlow(MinecraftClient client) {
        entityGlow = !entityGlow;
        GhostConfig.save();
        message(client, "Entity glow: " + (entityGlow ? "ON" : "OFF"));
    }

    public static void toggleItemGlow(MinecraftClient client) {
        itemGlow = !itemGlow;
        GhostConfig.save();
        message(client, "Item glow: " + (itemGlow ? "ON" : "OFF"));
    }

    public static void toggleGiftGlow(MinecraftClient client) {
        giftGlow = !giftGlow;
        GhostConfig.save();
        message(client, "Hunt gift glow: " + (giftGlow ? "ON" : "OFF"));
    }

    public static void toggleEntitiesAndItems(MinecraftClient client) {
        boolean on = !(entityGlow || itemGlow || giftGlow);
        entityGlow = on;
        itemGlow = on;
        giftGlow = on;
        GhostConfig.save();
        message(client, "Entity and item glow: " + (on ? "ON" : "OFF"));
    }

    public static void toggleLabels(MinecraftClient client) {
        labels = !labels;
        GhostConfig.save();
        message(client, "Name labels: " + (labels ? "ON" : "OFF"));
    }

    private static int nextOption(int[] options, int current) {
        for (int i = 0; i < options.length; i++) {
            if (options[i] == current) return options[(i + 1) % options.length];
        }
        return options[0];
    }

    public static void cycleGlowRange(int[] options) {
        glowChunkRadius = nextOption(options, glowChunkRadius);
        glowTicks = GLOW_SCAN_TICKS;
        GhostConfig.save();
    }

    public static void cycleEntityRange(int[] options) {
        entityRange = nextOption(options, entityRange);
        GhostConfig.save();
    }

    public static void requestRescan() {
        outlineTicks = RESCAN_TICKS;
        glowTicks = GLOW_SCAN_TICKS;
    }

    /** Re-draw all chunks so the invisible-block list takes effect. */
    public static void applyGhost(MinecraftClient client) {
        if (client.worldRenderer != null) {
            client.worldRenderer.reload();
        }
        outlineBlocks = List.of();
        requestRescan();
    }

    private static void message(MinecraftClient client, String text) {
        if (client.player != null) {
            client.player.sendMessage(Text.literal(text), true);
        }
    }

    // ------------------------------------------------------------------ entities and items
    private static void collectEntities(MinecraftClient mc, Vec3d cam, List<Glow> boxes, List<Label> texts) {
        ClientWorld world = mc.world;
        if (world == null || mc.player == null) return;

        Map<EntityType<?>, Integer> entityTargets = GhostConfig.entityTargets();
        Map<Item, Integer> itemTargets = GhostConfig.itemTargets();
        Integer anyItem = GhostConfig.anyItemColor();
        boolean doEntities = entityGlow && !entityTargets.isEmpty();
        boolean doItems = itemGlow && (!itemTargets.isEmpty() || anyItem != null);
        if (giftGlow && !GhostConfig.giftTargets().isEmpty()) collectGifts(mc, boxes, texts);
        if (!doEntities && !doItems) return;

        float tickDelta = mc.getRenderTickCounter().getTickDelta(false);
        double range = entityRange;
        double range2 = range * range;
        int found = 0;

        for (Entity e : world.getEntities()) {
            if (e == mc.player || e.isRemoved()) continue;
            double d2 = e.squaredDistanceTo(mc.player);
            if (d2 > range2) continue;

            Integer rgb;
            Text name;
            double grow;
            if (e instanceof ItemEntity ie) {
                if (!doItems) continue;
                ItemStack stack = ie.getStack();
                rgb = itemTargets.get(stack.getItem());
                if (rgb == null) rgb = anyItem;
                if (rgb == null) continue;
                name = Text.empty().append(stack.getName()).append(Text.literal(" x" + stack.getCount()));
                grow = 0.15;
            } else {
                if (!doEntities) continue;
                rgb = entityTargets.get(e.getType());
                if (rgb == null) continue;
                name = e.getDisplayName();
                grow = 0.02;
            }

            Vec3d p = e.getLerpedPos(tickDelta);
            Box b = e.getBoundingBox().offset(p.x - e.getX(), p.y - e.getY(), p.z - e.getZ()).expand(grow);
            boxes.add(new Glow(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ, rgb));

            if (labels && texts.size() < MAX_LABELS) {
                double dist = Math.sqrt(d2);
                Text full = Text.empty().append(name).append(Text.literal("  " + (int) dist + "m"));
                texts.add(new Label(full, p.x, b.maxY + 0.5, p.z, dist, rgb));
            }
            if (++found >= MAX_ENTITY_GLOWS) break;
        }
    }

    /** Hunt gifts are not real entities: the CobbleMoon mod draws them itself, so read its own list. */
    private static void collectGifts(MinecraftClient mc, List<Glow> boxes, List<Label> texts) {
        if (mc.player == null) return;
        Map<String, Integer> targets = GhostConfig.giftTargets();
        double range2 = (double) entityRange * entityRange;
        for (HuntBridge.Gift g : HuntBridge.read()) {
            Integer rgb = targets.get(g.tier());
            if (rgb == null) continue;
            double dx = g.x() - mc.player.getX(), dy = g.y() - mc.player.getY(), dz = g.z() - mc.player.getZ();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > range2) continue;
            boxes.add(new Glow(g.x() - 0.4, g.y(), g.z() - 0.4, g.x() + 0.4, g.y() + 0.95, g.z() + 0.4, rgb));
            if (labels && texts.size() < MAX_LABELS) {
                String tier = g.tier().substring(0, 1).toUpperCase() + g.tier().substring(1);
                double dist = Math.sqrt(d2);
                texts.add(new Label(Text.literal("Gift (" + tier + ")  " + (int) dist + "m"),
                        g.x(), g.y() + 1.3, g.z(), dist, rgb));
            }
        }
    }

    private static void drawLabels(MatrixStack matrices, Vec3d cam, Camera camera, MinecraftClient mc, List<Label> texts) {
        TextRenderer tr = mc.textRenderer;
        VertexConsumerProvider.Immediate imm = mc.getBufferBuilders().getEntityVertexConsumers();
        for (Label l : texts) {
            matrices.push();
            matrices.translate(l.x - cam.x, l.y - cam.y, l.z - cam.z);
            matrices.multiply(camera.getRotation());
            float scale = 0.025f * (float) Math.max(1.0, l.dist / 8.0);
            matrices.scale(scale, -scale, scale);
            Matrix4f m = matrices.peek().getPositionMatrix();
            float x = -tr.getWidth(l.text) / 2f;
            tr.draw(l.text, x, 0f, 0xFF000000 | l.rgb, false, m, imm,
                    TextRenderer.TextLayerType.SEE_THROUGH, 0x66000000, 0xF000F0);
            matrices.pop();
        }
        imm.draw();
    }

    // ------------------------------------------------------------------ glow rendering
    private static void drawGlows(MatrixStack matrices, Vec3d cam, List<Glow> glows) {
        Matrix4f m = matrices.peek().getPositionMatrix();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        RenderSystem.setShader(GameRenderer::getPositionColorProgram);

        BufferBuilder fill = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
        for (Glow g : glows) {
            float r = ((g.rgb >> 16) & 255) / 255f, gr = ((g.rgb >> 8) & 255) / 255f, b = (g.rgb & 255) / 255f;
            float x0 = (float) (g.x0 - cam.x), y0 = (float) (g.y0 - cam.y), z0 = (float) (g.z0 - cam.z);
            float x1 = (float) (g.x1 - cam.x), y1 = (float) (g.y1 - cam.y), z1 = (float) (g.z1 - cam.z);
            addBox(fill, m, x0, y0, z0, x1, y1, z1, r, gr, b, 0.30f);
            addBox(fill, m, x0 - 0.1f, y0 - 0.1f, z0 - 0.1f, x1 + 0.1f, y1 + 0.1f, z1 + 0.1f, r, gr, b, 0.12f);
        }
        BufferRenderer.drawWithGlobalProgram(fill.end());

        RenderSystem.lineWidth(2.5f);
        BufferBuilder edges = Tessellator.getInstance().begin(VertexFormat.DrawMode.DEBUG_LINES, VertexFormats.POSITION_COLOR);
        for (Glow g : glows) {
            float r = ((g.rgb >> 16) & 255) / 255f, gr = ((g.rgb >> 8) & 255) / 255f, b = (g.rgb & 255) / 255f;
            addEdges(edges, m,
                    (float) (g.x0 - cam.x), (float) (g.y0 - cam.y), (float) (g.z0 - cam.z),
                    (float) (g.x1 - cam.x), (float) (g.y1 - cam.y), (float) (g.z1 - cam.z),
                    r, gr, b, 1.0f);
        }
        BufferRenderer.drawWithGlobalProgram(edges.end());

        RenderSystem.lineWidth(1.0f);
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    private static void v(BufferBuilder b, Matrix4f m, float x, float y, float z, float r, float g, float bl, float a) {
        b.vertex(m, x, y, z).color(r, g, bl, a);
    }

    private static void addBox(BufferBuilder b, Matrix4f m, float x0, float y0, float z0, float x1, float y1, float z1,
                               float r, float g, float bl, float a) {
        v(b, m, x0, y0, z0, r, g, bl, a); v(b, m, x1, y0, z0, r, g, bl, a); v(b, m, x1, y0, z1, r, g, bl, a); v(b, m, x0, y0, z1, r, g, bl, a);
        v(b, m, x0, y1, z0, r, g, bl, a); v(b, m, x0, y1, z1, r, g, bl, a); v(b, m, x1, y1, z1, r, g, bl, a); v(b, m, x1, y1, z0, r, g, bl, a);
        v(b, m, x0, y0, z0, r, g, bl, a); v(b, m, x0, y1, z0, r, g, bl, a); v(b, m, x1, y1, z0, r, g, bl, a); v(b, m, x1, y0, z0, r, g, bl, a);
        v(b, m, x0, y0, z1, r, g, bl, a); v(b, m, x1, y0, z1, r, g, bl, a); v(b, m, x1, y1, z1, r, g, bl, a); v(b, m, x0, y1, z1, r, g, bl, a);
        v(b, m, x0, y0, z0, r, g, bl, a); v(b, m, x0, y0, z1, r, g, bl, a); v(b, m, x0, y1, z1, r, g, bl, a); v(b, m, x0, y1, z0, r, g, bl, a);
        v(b, m, x1, y0, z0, r, g, bl, a); v(b, m, x1, y1, z0, r, g, bl, a); v(b, m, x1, y1, z1, r, g, bl, a); v(b, m, x1, y0, z1, r, g, bl, a);
    }

    private static void addEdges(BufferBuilder b, Matrix4f m, float x0, float y0, float z0, float x1, float y1, float z1,
                                 float r, float g, float bl, float a) {
        float[][] c = {
                {x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1},
                {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}
        };
        int[][] e = {
                {0, 1}, {1, 2}, {2, 3}, {3, 0},
                {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}
        };
        for (int[] edge : e) {
            v(b, m, c[edge[0]][0], c[edge[0]][1], c[edge[0]][2], r, g, bl, a);
            v(b, m, c[edge[1]][0], c[edge[1]][1], c[edge[1]][2], r, g, bl, a);
        }
    }

    // ------------------------------------------------------------------ block scanning
    /** Invisible blocks that touch at least one visible block (cave walls, ore surfaces). */
    private static void rescanOutlines(MinecraftClient client) {
        ClientWorld world = client.world;
        if (world == null || client.player == null || GhostConfig.hidden().isEmpty()) {
            outlineBlocks = List.of();
            return;
        }
        BlockPos c = client.player.getBlockPos();
        List<BlockPos> result = new ArrayList<>();
        BlockPos.Mutable pos = new BlockPos.Mutable();
        BlockPos.Mutable neighbor = new BlockPos.Mutable();

        scan:
        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dy = -RADIUS; dy <= RADIUS; dy++) {
                for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                    pos.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    if (world.isOutOfHeightLimit(pos.getY())) continue;
                    if (!isHidden(world.getBlockState(pos))) continue;
                    for (Direction d : Direction.values()) {
                        neighbor.set(pos, d);
                        if (!isHidden(world.getBlockState(neighbor))) {
                            result.add(pos.toImmutable());
                            break;
                        }
                    }
                    if (result.size() >= MAX_OUTLINES) break scan;
                }
            }
        }
        outlineBlocks = result;
    }

    /** Find highlighted blocks in loaded chunks (skips chunk sections that can't contain them). */
    private static void rescanGlows(MinecraftClient client) {
        ClientWorld world = client.world;
        Map<Block, Integer> targets = GhostConfig.glowTargets();
        if (world == null || client.player == null || targets.isEmpty()) {
            blockGlows = List.of();
            return;
        }

        int radius = glowChunkRadius;
        ChunkPos cp = client.player.getChunkPos();
        List<Glow> result = new ArrayList<>();
        for (int cx = cp.x - radius; cx <= cp.x + radius; cx++) {
            for (int cz = cp.z - radius; cz <= cp.z + radius; cz++) {
                Chunk chunk = world.getChunk(cx, cz, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                ChunkSection[] sections = chunk.getSectionArray();
                for (int i = 0; i < sections.length; i++) {
                    ChunkSection section = sections[i];
                    if (section == null || section.isEmpty()) continue;
                    if (!section.hasAny(state -> targets.containsKey(state.getBlock()))) continue;
                    int baseY = chunk.getBottomY() + i * 16;
                    for (int x = 0; x < 16; x++) {
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                Integer rgb = targets.get(section.getBlockState(x, y, z).getBlock());
                                if (rgb != null) {
                                    double bx = cx * 16 + x, by = baseY + y, bz = cz * 16 + z;
                                    result.add(new Glow(bx, by, bz, bx + 1, by + 1, bz + 1, rgb));
                                    if (result.size() >= MAX_GLOWS) {
                                        blockGlows = result;
                                        return;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        blockGlows = result;
    }
}
