package net.earthcomputer.clientcommands.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.function.Predicate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import net.earthcomputer.clientcommands.event.ClientConnectionEvents;
import net.earthcomputer.clientcommands.event.ClientLevelEvents;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jspecify.annotations.Nullable;

import static com.mojang.brigadier.arguments.IntegerArgumentType.*;
import static dev.xpple.clientarguments.arguments.CBlockPosArgument.*;
import static dev.xpple.clientarguments.arguments.CBlockPredicateArgument.*;
import static dev.xpple.clientarguments.arguments.CBlockStateArgument.*;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.*;

public class GhostBlockCommand {

    private static final SimpleCommandExceptionType SET_FAILED_EXCEPTION = new SimpleCommandExceptionType(Component.translatable("commands.setblock.failed"));
    private static final SimpleCommandExceptionType FILL_FAILED_EXCEPTION = new SimpleCommandExceptionType(Component.translatable("commands.fill.failed"));

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, CommandBuildContext context) {
        registerCustom(dispatcher, context);
        dispatcher.register(literal("cghostblock")
            .then(literal("set")
                .then(argument("pos", blockPos())
                    .then(argument("block", blockState(context))
                        .executes(ctx -> setGhostBlock(ctx.getSource(), getBlockPos(ctx, "pos"), getBlockState(ctx, "block").getState())))))
            .then(literal("fill")
                .then(argument("from", blockPos())
                    .then(argument("to", blockPos())
                        .then(argument("block", blockState(context))
                            .executes(ctx -> fillGhostBlocks(ctx.getSource(), getBlockPos(ctx, "from"), getBlockPos(ctx, "to"), getBlockState(ctx, "block").getState(), pos -> true))
                            .then(literal("replace")
                                .then(argument("filter", blockPredicate(context))
                                    .executes(ctx -> fillGhostBlocks(ctx.getSource(), getBlockPos(ctx, "from"), getBlockPos(ctx, "to"), getBlockState(ctx, "block").getState(), getBlockPredicate(ctx, "filter"))))))))));
    }

    private static int setGhostBlock(FabricClientCommandSource source, BlockPos pos, BlockState state) throws CommandSyntaxException {
        ClientCommandHelper.requirePrivileges();
        ClientLevel level = source.getLevel();
        assert level != null;

        checkLoaded(level, pos);

        boolean result = level.setBlock(pos, state, 18);
        if (result) {
            source.sendFeedback(Component.translatable("commands.cghostblock.set.success"));
            return Command.SINGLE_SUCCESS;
        } else {
            throw SET_FAILED_EXCEPTION.create();
        }
    }

    private static int fillGhostBlocks(FabricClientCommandSource source, BlockPos from, BlockPos to, BlockState state, Predicate<BlockInWorld> filter) throws CommandSyntaxException {
        ClientCommandHelper.requirePrivileges();
        ClientLevel level = source.getLevel();
        assert level != null;

        checkLoaded(level, from);
        checkLoaded(level, to);

        BoundingBox range = BoundingBox.fromCorners(from, to);
        int successCount = 0;
        for (BlockPos pos : BlockPos.betweenClosed(range.minX(), range.minY(), range.minZ(), range.maxX(), range.maxY(), range.maxZ())) {
            if (filter.test(new BlockInWorld(level, pos, true))) {
                if (level.setBlock(pos, state, 18)) {
                    successCount++;
                }
            }
        }

        if (successCount == 0) {
            throw FILL_FAILED_EXCEPTION.create();
        }

        source.sendFeedback(Component.translatable("commands.cghostblock.fill.success", successCount));

        return successCount;
    }

    private static void checkLoaded(ClientLevel level, BlockPos pos) throws CommandSyntaxException {
        if (!level.hasChunkAt(pos)) {
            throw UNLOADED_EXCEPTION.create();
        } else if (!level.isInWorldBounds(pos)) {
            throw OUT_OF_WORLD_EXCEPTION.create();
        }
    }

    private static final int MAX_DIAMETER = 33;
    private static final int MAX_OFFSET = 128;
    private static final int MAX_TRACKED_SURF_BLOCKS = 4096;
    private static final double SUPPORT_EPSILON = 1.0E-7;
    private static final double MAX_SUPPORT_RECOVERY = 0.125;

    private record Replacement(int radius, BlockState state) {}
    private record SurfBlock(BlockState originalState, BlockState placedState) {}
    private record SurfOccupant(AABB bounds, CollisionContext context) {}
    private record SurfSupport(Entity entity, BlockPos pos, AABB surface) {}

    private static final class Surf {
        final Replacement replacement;
        final @Nullable Integer yLevel;
        final LinkedHashMap<BlockPos, SurfBlock> blocks;
        @Nullable Entity anchorEntity;
        @Nullable BlockPos anchor;
        @Nullable SurfSupport support;

        Surf(Replacement replacement, @Nullable Integer yLevel, @Nullable Surf previous) {
            this.replacement = replacement;
            this.yLevel = yLevel;
            this.blocks = previous == null ? new LinkedHashMap<>(16, 0.75f, true) : previous.blocks;
            if (previous != null) {
                this.anchorEntity = previous.anchorEntity;
                this.anchor = previous.anchor;
                this.support = previous.support;
            }
        }
    }

    private record Contrail(Replacement replacement, int distance, int height) {}

    private static @Nullable ClientLevel activeLevel;
    private static @Nullable Replacement circle;
    private static @Nullable Surf surf;
    private static @Nullable Contrail contrail;
    private static boolean runway;

    static {
        ClientTickEvents.START_CLIENT_TICK.register(client -> onTick(client, true));
        ClientTickEvents.END_CLIENT_TICK.register(client -> onTick(client, false));
        ClientLevelEvents.UNLOAD_LEVEL.register(_ -> reset());
        ClientConnectionEvents.DISCONNECT.register(GhostBlockCommand::reset);
    }

    private static void registerCustom(CommandDispatcher<FabricClientCommandSource> dispatcher, CommandBuildContext context) {
        dispatcher.register(literal("cghostblock")
            .then(literal("circle")
                .then(argument("diameter", integer(1, MAX_DIAMETER))
                    .then(argument("block", blockState(context))
                        .executes(ctx -> startCircle(ctx.getSource(), getInteger(ctx, "diameter"), getBlockState(ctx, "block").getState())))))
            .then(literal("surf")
                .then(argument("diameter", integer(1, MAX_DIAMETER))
                    .then(argument("block", blockState(context))
                        .executes(ctx -> startSurf(ctx.getSource(), getInteger(ctx, "diameter"), getBlockState(ctx, "block").getState(), null))
                        .then(argument("yLevel", integer())
                            .executes(ctx -> startSurf(ctx.getSource(), getInteger(ctx, "diameter"), getBlockState(ctx, "block").getState(), getInteger(ctx, "yLevel")))))))
            .then(literal("contrail")
                .then(argument("diameter", integer(1, MAX_DIAMETER))
                    .then(argument("block", blockState(context))
                        .then(argument("distance", integer(-MAX_OFFSET, MAX_OFFSET))
                            .then(argument("height", integer(-MAX_OFFSET, MAX_OFFSET))
                                .executes(ctx -> startContrail(ctx.getSource(), getInteger(ctx, "diameter"), getBlockState(ctx, "block").getState(), getInteger(ctx, "distance"), getInteger(ctx, "height"))))))))
            .then(literal("runway").executes(ctx -> startRunway(ctx.getSource())))
            .then(literal("stop").executes(ctx -> stop(ctx.getSource()))));
    }

    private static void prepare(FabricClientCommandSource source) throws CommandSyntaxException {
        ClientCommandHelper.requirePrivileges();
        ClientLevel level = source.getLevel();
        if (activeLevel != level) {
            reset();
            activeLevel = level;
        }
    }

    private static int startCircle(FabricClientCommandSource source, int diameter, BlockState state) throws CommandSyntaxException {
        prepare(source);
        circle = new Replacement(diameter / 2, state);
        source.sendFeedback(Component.translatable("commands.cghostblock.circle.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int startSurf(FabricClientCommandSource source, int diameter, BlockState state, @Nullable Integer yLevel) throws CommandSyntaxException {
        prepare(source);
        if (yLevel != null) {
            checkLoaded(Objects.requireNonNull(source.getLevel()), new BlockPos(source.getPlayer().getBlockX(), yLevel, source.getPlayer().getBlockZ()));
        }
        surf = new Surf(new Replacement(diameter / 2, state), yLevel, surf);
        source.sendFeedback(Component.translatable("commands.cghostblock.surf.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int startContrail(FabricClientCommandSource source, int diameter, BlockState state, int distance, int height) throws CommandSyntaxException {
        prepare(source);
        contrail = new Contrail(new Replacement(diameter / 2, state), distance, height);
        source.sendFeedback(Component.translatable("commands.cghostblock.contrail.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int startRunway(FabricClientCommandSource source) throws CommandSyntaxException {
        prepare(source);
        runway = true;
        source.sendFeedback(Component.translatable("commands.cghostblock.runway.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int stop(FabricClientCommandSource source) {
        reset();
        source.sendFeedback(Component.translatable("commands.cghostblock.stop.success"));
        return Command.SINGLE_SUCCESS;
    }

    private static void reset() {
        circle = null;
        surf = null;
        contrail = null;
        runway = false;
        activeLevel = null;
    }

    public static void onServerBlockUpdate(ClientLevel level, BlockPos pos) {
        Surf activeSurf = surf;
        if (activeLevel != level || activeSurf == null || activeSurf.anchor == null) {
            return;
        }
        BlockPos center = activeSurf.anchor;
        int dx = pos.getX() - center.getX();
        int dz = pos.getZ() - center.getZ();
        int radius = activeSurf.replacement.radius;
        if (pos.getY() == center.getY() && Math.abs(dx) <= radius && Math.abs(dz) <= radius
            && dx * dx + dz * dz <= radius * radius && !level.getBlockState(pos).equals(activeSurf.replacement.state)) {
            refreshSurfAfterServerUpdate(level);
        }
    }

    public static void onServerChunkLoad(ClientLevel level, ChunkPos chunk) {
        Surf activeSurf = surf;
        if (activeLevel != level || activeSurf == null || activeSurf.anchor == null) {
            return;
        }
        BlockPos center = activeSurf.anchor;
        int radius = activeSurf.replacement.radius;
        if (chunk.getMaxBlockX() >= center.getX() - radius && chunk.getMinBlockX() <= center.getX() + radius
            && chunk.getMaxBlockZ() >= center.getZ() - radius && chunk.getMinBlockZ() <= center.getZ() + radius) {
            refreshSurfAfterServerUpdate(level);
        }
    }

    private static void refreshSurfAfterServerUpdate(ClientLevel level) {
        Minecraft client = Minecraft.getInstance();
        if (client.isSameThread() && client.level == level) {
            onTick(client, true);
        }
    }

    private static void onTick(Minecraft client, boolean beforeMovement) {
        if (activeLevel == null || (beforeMovement && surf == null)) {
            return;
        }
        ClientLevel level = client.level;
        if (level != activeLevel || client.player == null) {
            reset();
            return;
        }
        try {
            ClientCommandHelper.requirePrivileges();
        } catch (CommandSyntaxException e) {
            reset();
            ClientCommandHelper.sendError(ComponentUtils.fromMessage(e.getRawMessage()));
            return;
        }
        if (surf != null) {
            Entity root = client.player.getRootVehicle();
            recoverSurfContact(level, surf, root);
            List<SurfOccupant> occupants = root.getSelfAndPassengers()
                .map(entity -> new SurfOccupant(entity.getBoundingBox().deflate(SUPPORT_EPSILON), CollisionContext.of(entity)))
                .toList();
            clearIntersectingSurfBlocks(level, surf, occupants);
            replaceSurfDisk(level, surfCenter(level, surf, root), surf, occupants, root);
        }
        if (beforeMovement) {
            return;
        }
        BlockPos footing = footing(client.player);
        if (circle != null) {
            replaceSphere(level, footing, circle, true);
        }
        if (contrail != null) {
            double yaw = Math.toRadians(client.player.getYRot());
            BlockPos center = BlockPos.containing(client.player.getX() + Math.sin(yaw) * contrail.distance,
                client.player.getY() + contrail.height, client.player.getZ() - Math.cos(yaw) * contrail.distance);
            replaceSphere(level, center, contrail.replacement, false);
        }
        if (runway && isLoaded(level, footing)) {
            place(level, client.player.blockPosition().above(2), level.getBlockState(footing));
        }
    }

    private static BlockPos footing(Entity player) {
        // Root vehicle bounds cover boats, rafts and modded mounts without a species list.
        Entity mount = player.getRootVehicle();
        return new BlockPos(mount.getBlockX(), Mth.floor(mount.getBoundingBox().minY + SUPPORT_EPSILON) - 1, mount.getBlockZ());
    }

    private static BlockPos surfCenter(ClientLevel level, Surf activeSurf, Entity root) {
        BlockPos support = footing(root);
        BlockPos previous = activeSurf.anchor;
        int x = support.getX();
        int z = support.getZ();
        if (activeSurf.anchorEntity == root && previous != null) {
            AABB bounds = root.getBoundingBox();
            // Keep one support cell at corners until the feet actually leave it.
            if (bounds.maxX > previous.getX() + SUPPORT_EPSILON && bounds.minX < previous.getX() + 1 - SUPPORT_EPSILON) {
                x = previous.getX();
            }
            if (bounds.maxZ > previous.getZ() + SUPPORT_EPSILON && bounds.minZ < previous.getZ() + 1 - SUPPORT_EPSILON) {
                z = previous.getZ();
            }
        }
        activeSurf.anchorEntity = root;
        int y = activeSurf.yLevel == null ? automaticSurfY(level, activeSurf.replacement.state, root, x, z) : activeSurf.yLevel;
        activeSurf.anchor = new BlockPos(x, y, z);
        return activeSurf.anchor;
    }

    private static int automaticSurfY(ClientLevel level, BlockState state, Entity root, int x, int z) {
        AABB feet = root.getBoundingBox();
        BlockPos probe = new BlockPos(x, Mth.floor(feet.minY + SUPPORT_EPSILON) - 1, z);
        double collisionHeight = Double.NEGATIVE_INFINITY;
        for (AABB shape : state.getCollisionShape(level, probe, CollisionContext.of(root)).toAabbs()) {
            if (shape.maxX + x > feet.minX + SUPPORT_EPSILON && shape.minX + x < feet.maxX - SUPPORT_EPSILON
                && shape.maxZ + z > feet.minZ + SUPPORT_EPSILON && shape.minZ + z < feet.maxZ - SUPPORT_EPSILON) {
                collisionHeight = Math.max(collisionHeight, shape.maxY);
            }
        }
        // Empty shapes keep the existing fluid placement; partial blocks use their real support height.
        if (!Double.isFinite(collisionHeight)) {
            collisionHeight = 1;
        }
        return Mth.floor(feet.minY - collisionHeight + SUPPORT_EPSILON);
    }

    private static void recoverSurfContact(ClientLevel level, Surf activeSurf, Entity root) {
        SurfSupport support = activeSurf.support;
        if (support == null || support.entity != root || !isLoaded(level, support.pos)) {
            return;
        }
        AABB body = root.getBoundingBox();
        AABB surface = support.surface;
        double rise = surface.maxY - body.minY;
        if (rise <= SUPPORT_EPSILON || rise > MAX_SUPPORT_RECOVERY
            || body.maxX <= surface.minX + SUPPORT_EPSILON || body.minX >= surface.maxX - SUPPORT_EPSILON
            || body.maxZ <= surface.minZ + SUPPORT_EPSILON || body.minZ >= surface.maxZ - SUPPORT_EPSILON) {
            return;
        }
        List<Entity> occupants = root.getSelfAndPassengers().toList();
        for (Entity occupant : occupants) {
            AABB recovered = occupant.getBoundingBox().move(0, rise, 0).deflate(SUPPORT_EPSILON);
            if (level.getBlockCollisions(occupant, recovered).iterator().hasNext()) {
                return;
            }
        }
        // A missing packet-refreshed floor or tiny settling movement must not lower the whole platform row.
        for (Entity occupant : occupants) {
            occupant.setPos(occupant.getX(), occupant.getY() + rise, occupant.getZ());
        }
        if (root.getDeltaMovement().y <= 0) {
            root.setDeltaMovement(root.getDeltaMovement().multiply(1, 0, 1));
            root.setOnGround(true);
        }
    }

    private static void replaceSphere(ClientLevel level, BlockPos center, Replacement replacement, boolean surfaceOnly) {
        int radius = replacement.radius;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dy * dy + dz * dz > radius * radius) {
                        continue;
                    }
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (isLoaded(level, pos) && (!surfaceOnly || shouldReplaceSurface(level, pos))) {
                        place(level, pos, replacement.state);
                    }
                }
            }
        }
    }

    private static void replaceSurfDisk(ClientLevel level, BlockPos center, Surf activeSurf, List<SurfOccupant> occupants, Entity root) {
        int radius = activeSurf.replacement.radius;
        BlockState state = activeSurf.replacement.state;
        activeSurf.support = null;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz <= radius * radius) {
                    BlockPos pos = center.offset(dx, 0, dz);
                    if (!isLoaded(level, pos) || !isSafeSurfPlacement(level, pos, state, occupants)) {
                        continue;
                    }
                    BlockState current = level.getBlockState(pos);
                    SurfBlock previous = activeSurf.blocks.get(pos);
                    if (!current.equals(state)) {
                        BlockState original = previous != null && current.equals(previous.placedState) ? previous.originalState : current;
                        if (!level.setBlock(pos, state, 18)) {
                            continue;
                        }
                        activeSurf.blocks.put(pos, new SurfBlock(original, state));
                        // Bound memory while retaining recent trail blocks for collision recovery.
                        if (activeSurf.blocks.size() > MAX_TRACKED_SURF_BLOCKS) {
                            activeSurf.blocks.pollFirstEntry();
                        }
                    }
                    rememberSurfSupport(level, activeSurf, root, pos, state);
                }
            }
        }
    }

    private static void rememberSurfSupport(ClientLevel level, Surf activeSurf, Entity root, BlockPos pos, BlockState state) {
        AABB feet = root.getBoundingBox();
        for (AABB shape : state.getCollisionShape(level, pos, CollisionContext.of(root)).toAabbs()) {
            AABB surface = shape.move(pos.getX(), pos.getY(), pos.getZ());
            if (surface.maxY <= feet.minY + SUPPORT_EPSILON
                && surface.maxX > feet.minX + SUPPORT_EPSILON && surface.minX < feet.maxX - SUPPORT_EPSILON
                && surface.maxZ > feet.minZ + SUPPORT_EPSILON && surface.minZ < feet.maxZ - SUPPORT_EPSILON
                && (activeSurf.support == null || surface.maxY > activeSurf.support.surface.maxY)) {
                activeSurf.support = new SurfSupport(root, pos, surface);
            }
        }
    }

    private static void clearIntersectingSurfBlocks(ClientLevel level, Surf activeSurf, List<SurfOccupant> occupants) {
        var entries = activeSurf.blocks.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            BlockPos pos = entry.getKey();
            SurfBlock block = entry.getValue();
            if (!isLoaded(level, pos) || !level.getBlockState(pos).equals(block.placedState)) {
                // A server update or another command owns this position now.
                entries.remove();
            } else if (!isSafeSurfPlacement(level, pos, block.placedState, occupants)) {
                level.setBlock(pos, block.originalState, 18);
                entries.remove();
            }
        }
    }

    private static boolean isSafeSurfPlacement(ClientLevel level, BlockPos pos, BlockState state, List<SurfOccupant> occupants) {
        for (SurfOccupant occupant : occupants) {
            AABB body = occupant.bounds;
            for (AABB shape : state.getCollisionShape(level, pos, occupant.context).toAabbs()) {
                if (shape.intersects(body.minX - pos.getX(), body.minY - pos.getY(), body.minZ - pos.getZ(),
                    body.maxX - pos.getX(), body.maxY - pos.getY(), body.maxZ - pos.getZ())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean shouldReplaceSurface(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        // Tags cover material variants; collision and occlusion cover equivalent modded shapes.
        if (state.isAir() || !state.getFluidState().isEmpty() || state.hasBlockEntity() || !state.canOcclude()
            || state.is(BlockTags.STAIRS) || state.is(BlockTags.SLABS) || state.is(BlockTags.DOORS)
            || state.is(BlockTags.TRAPDOORS) || state.is(BlockTags.FENCES) || state.is(BlockTags.FENCE_GATES)
            || state.is(BlockTags.WALLS) || !state.isCollisionShapeFullBlock(level, pos)) {
            return false;
        }
        BlockPos above = pos.above();
        if (!level.isInWorldBounds(above)) {
            return true;
        }
        BlockState aboveState = level.getBlockState(above);
        return aboveState.getFluidState().isEmpty() && aboveState.getCollisionShape(level, above).isEmpty();
    }

    private static boolean isLoaded(ClientLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.hasChunkAt(pos);
    }

    private static void place(ClientLevel level, BlockPos pos, BlockState state) {
        if (isLoaded(level, pos)) {
            level.setBlock(pos, state, 18);
        }
    }
}
