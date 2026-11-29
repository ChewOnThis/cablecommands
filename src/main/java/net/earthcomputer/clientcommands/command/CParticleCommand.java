package net.earthcomputer.clientcommands.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.ArrayList;
import java.util.List;
import net.earthcomputer.clientcommands.event.ClientConnectionEvents;
import net.earthcomputer.clientcommands.event.ClientLevelEvents;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

import static com.mojang.brigadier.arguments.FloatArgumentType.*;
import static com.mojang.brigadier.arguments.IntegerArgumentType.*;
import static dev.xpple.clientarguments.arguments.CParticleArgument.*;
import static dev.xpple.clientarguments.arguments.CVec3Argument.*;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.*;

public class CParticleCommand {

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, CommandBuildContext context) {
        registerCustom(dispatcher, context);
        dispatcher.register(literal("cparticle")
            .then(argument("name", particle(context))
                .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), ctx.getSource().getPlayer().position(), Vec3.ZERO, 1, 1, false))
                .then(argument("pos", vec3())
                    .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), getVec3(ctx, "pos"), Vec3.ZERO, 1, 1, false))
                    .then(argument("delta", vec3(false))
                        .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), getVec3(ctx, "pos"), getVec3(ctx, "delta"), 1, 1, false))
                        .then(argument("speed", floatArg(0))
                            .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), getVec3(ctx, "pos"), getVec3(ctx, "delta"), getFloat(ctx, "speed"), 1, false))
                            .then(argument("count", integer(0))
                                .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), getVec3(ctx, "pos"), getVec3(ctx, "delta"), getFloat(ctx, "speed"), getInteger(ctx, "count"), false))
                                .then(literal("normal")
                                    .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), getVec3(ctx, "pos"), getVec3(ctx, "delta"), getFloat(ctx, "speed"), getInteger(ctx, "count"), false)))
                                .then(literal("force")
                                    .executes(ctx -> spawnParticle(ctx.getSource(), getParticle(ctx, "name"), getVec3(ctx, "pos"), getVec3(ctx, "delta"), getFloat(ctx, "speed"), getInteger(ctx, "count"), true)))))))));
    }

    private static int spawnParticle(FabricClientCommandSource source, ParticleOptions parameters, Vec3 pos, Vec3 delta, float speed, int count, boolean force) throws CommandSyntaxException {
        if (count == 0) {
            source.getLevel().addAlwaysVisibleParticle(parameters, force, pos.x, pos.y, pos.z, delta.x * speed, delta.y * speed, delta.z * speed);
        } else {
            final RandomSource random = source.getClient().getConnection().getLevel().getRandom();
            for (int i = 0; i < count; i++) {
                source.getLevel().addAlwaysVisibleParticle(parameters, force, pos.x + delta.x * random.nextGaussian(), pos.y + delta.y * random.nextGaussian(), pos.z + delta.z * random.nextGaussian(), speed * random.nextGaussian(), speed * random.nextGaussian(), speed * random.nextGaussian());
            }
        }
        source.sendFeedback(Component.translatable("commands.cparticle.success",
            BuiltInRegistries.PARTICLE_TYPE.getKey(parameters.getType()).toString()));
        return Command.SINGLE_SUCCESS;
    }
    private static final int MAX_STACKED_CONTRAILS = 4;
    private static final int MAX_ACTIVE_CONTRAILS = 32;
    private static final int MAX_PARTICLES_PER_TICK = 4096;
    private static final SimpleCommandExceptionType CONTRAIL_LIMIT_EXCEPTION = new SimpleCommandExceptionType(Component.translatable("commands.cparticle.contrail.limit"));
    private static final List<ContrailConfig> activeContrails = new ArrayList<>();

    private record ContrailConfig(ParticleOptions particle, float distance, float height, Vec3 delta, float speed, int count, boolean force) {}

    static {
        ClientTickEvents.END_CLIENT_TICK.register(CParticleCommand::onTick);
        ClientLevelEvents.UNLOAD_LEVEL.register(_ -> activeContrails.clear());
        ClientConnectionEvents.DISCONNECT.register(activeContrails::clear);
    }

    private static void registerCustom(CommandDispatcher<FabricClientCommandSource> dispatcher, CommandBuildContext context) {
        dispatcher.register(literal("cparticle")
            .then(literal("contrail").then(contrailArguments(context, 0)))
            .then(literal("stopContrail").executes(ctx -> stopAllContrails(ctx.getSource()))));
    }

    private static RequiredArgumentBuilder<FabricClientCommandSource, ParticleOptions> contrailArguments(CommandBuildContext context, int index) {
        Command<FabricClientCommandSource> add = ctx -> addContrails(ctx, index + 1);
        RequiredArgumentBuilder<FabricClientCommandSource, Integer> count = argument("count" + index, integer(0, 256)).executes(add);
        LiteralArgumentBuilder<FabricClientCommandSource> normal = literal("normal").executes(add);
        LiteralArgumentBuilder<FabricClientCommandSource> force = literal("force").executes(add);
        if (index + 1 < MAX_STACKED_CONTRAILS) {
            var with = literal("with").then(contrailArguments(context, index + 1)).build();
            count.then(with);
            normal.then(with);
            force.then(with);
        }
        count.then(normal).then(force);
        return argument("particle" + index, particle(context))
            .then(argument("distance" + index, floatArg(-100, 100))
                .then(argument("height" + index, floatArg(-100, 100))
                    .then(argument("delta" + index, vec3(false))
                        .then(argument("speed" + index, floatArg(0))
                            .then(count)))));
    }

    private static int addContrails(CommandContext<FabricClientCommandSource> context, int count) throws CommandSyntaxException {
        List<ContrailConfig> additions = new ArrayList<>();
        var nodes = context.getNodes();
        for (int index = 0; index < count; index++) {
            boolean force = false;
            for (int nodeIndex = 0; nodeIndex + 1 < nodes.size(); nodeIndex++) {
                if (nodes.get(nodeIndex).getNode().getName().equals("count" + index)) {
                    force = nodes.get(nodeIndex + 1).getNode().getName().equals("force");
                    break;
                }
            }
            additions.add(new ContrailConfig(getParticle(context, "particle" + index), getFloat(context, "distance" + index),
                getFloat(context, "height" + index), getVec3(context, "delta" + index), getFloat(context, "speed" + index),
                getInteger(context, "count" + index), force));
        }
        int particles = activeContrails.stream().mapToInt(config -> Math.max(1, config.count)).sum()
            + additions.stream().mapToInt(config -> Math.max(1, config.count)).sum();
        if (activeContrails.size() + additions.size() > MAX_ACTIVE_CONTRAILS || particles > MAX_PARTICLES_PER_TICK) {
            throw CONTRAIL_LIMIT_EXCEPTION.create();
        }
        activeContrails.addAll(additions);
        context.getSource().sendFeedback(Component.translatable("commands.cparticle.contrail.added", additions.size()));
        return additions.size();
    }

    private static int stopAllContrails(FabricClientCommandSource source) {
        activeContrails.clear();
        source.sendFeedback(Component.translatable("commands.cparticle.contrail.stopped"));
        return Command.SINGLE_SUCCESS;
    }

    private static void onTick(Minecraft client) {
        ClientLevel level = client.level;
        if (level == null || client.player == null) {
            activeContrails.clear();
            return;
        }
        double yaw = Math.toRadians(client.player.getYRot());
        for (ContrailConfig config : activeContrails) {
            Vec3 pos = client.player.position().add(Math.sin(yaw) * config.distance, config.height, -Math.cos(yaw) * config.distance);
            emitParticles(level, config.particle, pos, config.delta, config.speed, config.count, config.force);
        }
    }

    private static void emitParticles(ClientLevel level, ParticleOptions parameters, Vec3 pos, Vec3 delta, float speed, int count, boolean force) {
        if (count == 0) {
            level.addAlwaysVisibleParticle(parameters, force, pos.x, pos.y, pos.z, delta.x * speed, delta.y * speed, delta.z * speed);
        } else {
            final RandomSource random = level.getRandom();
            for (int i = 0; i < count; i++) {
                level.addAlwaysVisibleParticle(parameters, force, pos.x + delta.x * random.nextGaussian(), pos.y + delta.y * random.nextGaussian(), pos.z + delta.z * random.nextGaussian(), speed * random.nextGaussian(), speed * random.nextGaussian(), speed * random.nextGaussian());
            }
        }
    }
}
