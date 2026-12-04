package com.example.ghoststone.mixin;

import com.example.ghoststone.GhostStoneClient;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Vanilla renderer face culling. */
@Mixin(Block.class)
public abstract class BlockMixin {
    @Inject(method = "shouldDrawSide", at = @At("HEAD"), cancellable = true)
    private static void ghoststone$shouldDrawSide(BlockState state, BlockView world, BlockPos pos,
                                                  Direction side, BlockPos otherPos,
                                                  CallbackInfoReturnable<Boolean> cir) {
        if (!GhostStoneClient.enabled) return;
        if (GhostStoneClient.isHidden(state)) {
            cir.setReturnValue(false);
        } else if (GhostStoneClient.isHidden(world.getBlockState(otherPos))) {
            cir.setReturnValue(true);
        }
    }
}
