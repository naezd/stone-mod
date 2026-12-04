package com.example.ghoststone;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.Set;

public class GhostStoneClient implements ClientModInitializer {
    public static volatile boolean enabled = true;

    // Add more blocks here (dirt, netherrack, ...) to make them invisible too.
    private static final Set<Block> HIDDEN = Set.of(
            Blocks.STONE, Blocks.DEEPSLATE
    );

    public static boolean isHidden(BlockState state) {
        return HIDDEN.contains(state.getBlock());
    }

    private static KeyBinding toggleKey;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.ghoststone.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.ghoststone"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                apply(client);
                if (client.player != null) {
                    client.player.sendMessage(Text.literal("Ghost Stone: " + (enabled ? "ON" : "OFF")), true);
                }
            }
        });
    }

    private static void apply(MinecraftClient client) {
        // Don't skip chunks that are fully enclosed by solid blocks while stone is invisible.
        client.chunkCullingEnabled = !enabled;
        if (client.worldRenderer != null) {
            client.worldRenderer.reload();
        }
    }
}
