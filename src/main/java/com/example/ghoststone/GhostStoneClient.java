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
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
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
import net.minecraft.text.Text;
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

    // Settings
    private static final int RADIUS = 10;            // outline radius around you (blocks)
    private static final int MAX_OUTLINES = 8000;
    private static final int RESCAN_TICKS = 10;
    private static final float LINE_R = 0.85f, LINE_G = 0.85f, LINE_B = 0.85f, LINE_A = 0.55f;
    private static final int GLOW_SCAN_TICKS = 20;
    private static final int MAX_GLOWS = 4000;

    private record Glow(BlockPos pos, int rgb) {}

    private static volatile List<BlockPos> outlineBlocks = List.of();
    private static volatile List<Glow> glowBlocks = List.of();
    private static int outlineTicks = 0;
    private static int glowTicks = 0;

    /** Used by the render mixins. Must stay fast. */
    public static boolean isHidden(BlockState state) {
        Set<Block> h = GhostConfig.hidden();
        return !h.isEmpty() && h.contains(state.getBlock());
    }

    private static KeyBinding toggleKey, outlineKey, highlightKey, menuKey;

    @Override
    public void onInitializeClient() {
        GhostConfig.load();
        // Mods register their blocks during startup, so resolve the saved ids again once everything is loaded.
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> GhostConfig.rebuild());

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.ghoststone"));
        outlineKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.outlines", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "category.ghoststone"));
        highlightKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.highlight", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_J, "category.ghoststone"));
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.menu", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "category.ghoststone"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) toggleGhost(client);
            while (outlineKey.wasPressed()) toggleOutlines(client);
            while (highlightKey.wasPressed()) toggleGlow(client);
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
            Vec3d cam = context.camera().getPos();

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

            // 2) glowing blocks (drawn through walls)
            List<Glow> glows = glowBlocks;
            if (highlights && !glows.isEmpty()) {
                drawGlows(matrices, cam, glows);
            }
        });
    }

    // ------------------------------------------------------------------ actions (used by keys and the menu)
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
        if (!highlights) glowBlocks = List.of();
        GhostConfig.save();
        message(client, "Block glow: " + (highlights ? "ON" : "OFF"));
    }

    public static void cycleGlowRange(int[] options) {
        int next = options[0];
        for (int i = 0; i < options.length; i++) {
            if (options[i] == glowChunkRadius) {
                next = options[(i + 1) % options.length];
                break;
            }
        }
        glowChunkRadius = next;
        glowTicks = GLOW_SCAN_TICKS;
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

    // ------------------------------------------------------------------ glow rendering
    private static void drawGlows(MatrixStack matrices, Vec3d cam, List<Glow> glows) {
        matrices.push();
        matrices.translate(-cam.x, -cam.y, -cam.z);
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
            float x = g.pos.getX(), y = g.pos.getY(), z = g.pos.getZ();
            addBox(fill, m, x - 0.002f, y - 0.002f, z - 0.002f, x + 1.002f, y + 1.002f, z + 1.002f, r, gr, b, 0.30f);
            addBox(fill, m, x - 0.12f, y - 0.12f, z - 0.12f, x + 1.12f, y + 1.12f, z + 1.12f, r, gr, b, 0.12f);
        }
        BufferRenderer.drawWithGlobalProgram(fill.end());

        RenderSystem.lineWidth(2.5f);
        BufferBuilder edges = Tessellator.getInstance().begin(VertexFormat.DrawMode.DEBUG_LINES, VertexFormats.POSITION_COLOR);
        for (Glow g : glows) {
            float r = ((g.rgb >> 16) & 255) / 255f, gr = ((g.rgb >> 8) & 255) / 255f, b = (g.rgb & 255) / 255f;
            float x = g.pos.getX(), y = g.pos.getY(), z = g.pos.getZ();
            addEdges(edges, m, x, y, z, x + 1, y + 1, z + 1, r, gr, b, 1.0f);
        }
        BufferRenderer.drawWithGlobalProgram(edges.end());

        RenderSystem.lineWidth(1.0f);
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
        matrices.pop();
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

    // ------------------------------------------------------------------ scanning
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
            glowBlocks = List.of();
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
                                    result.add(new Glow(new BlockPos(cx * 16 + x, baseY + y, cz * 16 + z), rgb));
                                    if (result.size() >= MAX_GLOWS) {
                                        glowBlocks = result;
                                        return;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        glowBlocks = result;
    }
}
