package com.example.ghoststone;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class GhostStoneClient implements ClientModInitializer {
    public static volatile boolean enabled = true;
    private static volatile boolean outlines = true;

    // Add more blocks here to make them invisible too.
    private static final Set<Block> HIDDEN = Set.of(
            Blocks.STONE, Blocks.DEEPSLATE,
            Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE,
            Blocks.NETHERRACK
    );

    // Outline settings
    private static final int RADIUS = 10;          // how far around you outlines are drawn
    private static final int MAX_OUTLINES = 8000;  // safety cap for performance
    private static final int RESCAN_TICKS = 10;    // how often the outline list refreshes
    private static final float LINE_R = 0.85f, LINE_G = 0.85f, LINE_B = 0.85f, LINE_A = 0.55f;

    private static volatile List<BlockPos> outlineBlocks = List.of();
    private static int tickCounter = 0;

    public static boolean isHidden(BlockState state) {
        return HIDDEN.contains(state.getBlock());
    }

    private static KeyBinding toggleKey;
    private static KeyBinding outlineKey;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.ghoststone"));
        outlineKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.outlines", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "category.ghoststone"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                apply(client);
                message(client, "Ghost Stone: " + (enabled ? "ON" : "OFF"));
            }
            while (outlineKey.wasPressed()) {
                outlines = !outlines;
                message(client, "Block outlines: " + (outlines ? "ON" : "OFF"));
            }
            if (enabled && outlines && ++tickCounter >= RESCAN_TICKS) {
                tickCounter = 0;
                rescan(client);
            }
        });

        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            if (!enabled || !outlines) return;
            List<BlockPos> list = outlineBlocks;
            VertexConsumerProvider consumers = context.consumers();
            MatrixStack matrices = context.matrixStack();
            if (list.isEmpty() || consumers == null || matrices == null) return;

            Vec3d cam = context.camera().getPos();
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
        });
    }

    /** Collect invisible blocks that touch at least one visible block (cave walls, ore surfaces). */
    private static void rescan(MinecraftClient client) {
        ClientWorld world = client.world;
        if (world == null || client.player == null) {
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

    private static void message(MinecraftClient client, String text) {
        if (client.player != null) {
            client.player.sendMessage(Text.literal(text), true);
        }
    }

    private static void apply(MinecraftClient client) {
        // Don't skip chunks that are fully enclosed by solid blocks while stone is invisible.
        client.chunkCullingEnabled = !enabled;
        if (client.worldRenderer != null) {
            client.worldRenderer.reload();
        }
        outlineBlocks = List.of();
        tickCounter = RESCAN_TICKS;
    }
}
