package com.example.ghoststone.mixin;

import com.example.ghoststone.GhostStoneClient;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sodium replaces vanilla face culling with its own cache; hook that too.
 * Both the 0.6.x and 0.5.x package names are listed. If Sodium is absent or the
 * method is missing, this mixin is simply skipped (require = 0).
 */
@Pseudo
@Mixin(targets = {
        "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockOcclusionCache",
        "me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockOcclusionCache"
}, remap = false)
public abstract class SodiumOcclusionMixin {
    @Inject(method = "shouldDrawSide", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void ghoststone$shouldDrawSide(BlockState selfState, BlockView view, BlockPos pos,
                                           Direction facing, CallbackInfoReturnable<Boolean> cir) {
        if (!GhostStoneClient.enabled) return;
        if (GhostStoneClient.isHidden(selfState)) {
            cir.setReturnValue(false);
        } else if (GhostStoneClient.isHidden(view.getBlockState(pos.offset(facing)))) {
            cir.setReturnValue(true);
        }
    }
}
