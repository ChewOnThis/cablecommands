package net.earthcomputer.clientcommands.mixin.commands.ghostblock;

import net.earthcomputer.clientcommands.command.GhostBlockCommand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractBoat.class)
public class AbstractBoatMixin {
    @Inject(method = "tick()V", at = @At("HEAD"))
    private void prepareSurfVehicleTick(CallbackInfo ci) {
        GhostBlockCommand.beforeSurfVehicleTick((Entity) (Object) this);
    }
}
