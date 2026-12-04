package net.earthcomputer.clientcommands.mixin.commands.ghostblock;

import net.earthcomputer.clientcommands.command.GhostBlockCommand;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Shadow
    private int rightClickDelay;

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void consumeGhostBlockInteraction(CallbackInfo ci) {
        if (GhostBlockCommand.onRightClickGhostBlock()) {
            rightClickDelay = 4;
            ci.cancel();
        }
    }
}
