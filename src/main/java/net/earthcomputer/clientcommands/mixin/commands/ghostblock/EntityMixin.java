package net.earthcomputer.clientcommands.mixin.commands.ghostblock;

import net.earthcomputer.clientcommands.command.GhostBlockCommand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public class EntityMixin {
    @Inject(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"))
    private void prepareSurfMovement(MoverType type, Vec3 movement, CallbackInfo ci) {
        GhostBlockCommand.beforeSurfMove((Entity) (Object) this, movement);
    }
}
