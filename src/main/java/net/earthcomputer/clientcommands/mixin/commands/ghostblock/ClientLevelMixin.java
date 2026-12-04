package net.earthcomputer.clientcommands.mixin.commands.ghostblock;

import net.earthcomputer.clientcommands.command.GhostBlockCommand;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public class ClientLevelMixin {
    @Inject(method = "setServerVerifiedBlockState", at = @At("RETURN"))
    private void afterServerBlockUpdate(BlockPos pos, BlockState state, int flags, CallbackInfo ci) {
        GhostBlockCommand.onServerBlockUpdate((ClientLevel) (Object) this, pos, state);
    }

    @Inject(method = "syncBlockState", at = @At("RETURN"))
    private void afterPredictionSync(BlockPos pos, BlockState state, Vec3 playerPos, CallbackInfo ci) {
        GhostBlockCommand.onServerBlockUpdate((ClientLevel) (Object) this, pos, state);
    }

    @Inject(method = "onChunkLoaded", at = @At("RETURN"))
    private void afterChunkLoad(ChunkPos pos, CallbackInfo ci) {
        GhostBlockCommand.onServerChunkLoad((ClientLevel) (Object) this, pos);
    }
}
