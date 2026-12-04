package net.earthcomputer.clientcommands.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.function.Predicate;
import java.util.ArrayList;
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
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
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

        boolean result = writeGhostBlock(level, pos, state, false);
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
                if (writeGhostBlock(level, pos, state, false)) {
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
    private static final int MAX_TRACKED_GHOST_BLOCKS = 65536;
    private static final double SUPPORT_EPSILON = 1.0E-7;
    private static final double MAX_SUPPORT_RECOVERY = 1;
    private static final double SUPPORT_CLICK_TOLERANCE = 0.125;

    private record Replacement(int radius, BlockState state) {}
    private record SurfBlock(BlockState originalState, BlockState placedState) {}
    private record SurfOccupant(AABB bounds, CollisionContext context) {}
    private record SurfSupport(Entity entity, BlockPos pos, AABB surface) {}
    private record SurfDescent(Entity entity, int targetY, @Nullable Integer previousFixedY, @Nullable Integer previousAutomaticY) {}

    private static final class Surf {
        final Replacement replacement;
        @Nullable Integer yLevel;
        final LinkedHashMap<BlockPos, SurfBlock> blocks;
        @Nullable Entity anchorEntity;
        @Nullable BlockPos anchor;
        @Nullable SurfSupport support;
        @Nullable SurfSupport lastSupport;
        @Nullable SurfDescent descent;
        @Nullable Integer automaticY;

        Surf(Replacement replacement, @Nullable Integer yLevel, @Nullable Surf previous) {
            this.replacement = replacement;
            this.yLevel = yLevel;
            this.blocks = previous == null ? new LinkedHashMap<>(16, 0.75f, true) : previous.blocks;
            if (previous != null) {
                this.anchorEntity = previous.anchorEntity;
                this.anchor = previous.anchor;
                if (replacement.state.equals(previous.replacement.state)) {
                    this.support = previous.support;
                    this.lastSupport = previous.lastSupport;
                }
                if (replacement.state.equals(previous.replacement.state) && yLevel == null && previous.yLevel == null) {
                    this.automaticY = previous.automaticY;
                }
            }
        }
    }

    private record Contrail(Replacement replacement, int distance, int height) {}

    private static @Nullable ClientLevel activeLevel;
    private static @Nullable Replacement circle;
    private static @Nullable Surf surf;
    private static @Nullable Contrail contrail;
    private static boolean runway;
    private static @Nullable ClientLevel ghostLevel;
    private static final LinkedHashMap<BlockPos, SurfBlock> ghostBlocks = new LinkedHashMap<>(16, 0.75f, true);
    private static final LinkedHashMap<BlockPos, Double> deletedGhostBlocks = new LinkedHashMap<>();
    private static boolean ghostUseHeld;

    static {
        ClientTickEvents.START_CLIENT_TICK.register(client -> onTick(client, true));
        ClientTickEvents.END_CLIENT_TICK.register(client -> onTick(client, false));
        ClientLevelEvents.UNLOAD_LEVEL.register(_ -> resetWorld());
        ClientConnectionEvents.DISCONNECT.register(GhostBlockCommand::resetWorld);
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
        deletedGhostBlocks.clear();
        circle = new Replacement(diameter / 2, state);
        source.sendFeedback(Component.translatable("commands.cghostblock.circle.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int startSurf(FabricClientCommandSource source, int diameter, BlockState state, @Nullable Integer yLevel) throws CommandSyntaxException {
        prepare(source);
        if (yLevel != null) {
            checkLoaded(Objects.requireNonNull(source.getLevel()), new BlockPos(source.getPlayer().getBlockX(), yLevel, source.getPlayer().getBlockZ()));
        }
        deletedGhostBlocks.clear();
        surf = new Surf(new Replacement(diameter / 2, state), yLevel, surf);
        source.sendFeedback(Component.translatable("commands.cghostblock.surf.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int startContrail(FabricClientCommandSource source, int diameter, BlockState state, int distance, int height) throws CommandSyntaxException {
        prepare(source);
        deletedGhostBlocks.clear();
        contrail = new Contrail(new Replacement(diameter / 2, state), distance, height);
        source.sendFeedback(Component.translatable("commands.cghostblock.contrail.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int startRunway(FabricClientCommandSource source) throws CommandSyntaxException {
        prepare(source);
        deletedGhostBlocks.clear();
        runway = true;
        source.sendFeedback(Component.translatable("commands.cghostblock.runway.started"));
        return Command.SINGLE_SUCCESS;
    }

    private static int stop(FabricClientCommandSource source) {
        reset();
        deletedGhostBlocks.clear();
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

    private static void resetWorld() {
        reset();
        ghostBlocks.clear();
        deletedGhostBlocks.clear();
        ghostLevel = null;
        ghostUseHeld = false;
    }

    private static void bindGhostWorld(ClientLevel level) {
        if (ghostLevel != level) {
            ghostBlocks.clear();
            deletedGhostBlocks.clear();
            ghostLevel = level;
        }
    }

    private static boolean writeGhostBlock(ClientLevel level, BlockPos pos, BlockState state, boolean continuous) {
        bindGhostWorld(level);
        if (continuous && deletedGhostBlocks.containsKey(pos)) {
            return false;
        }
        if (!continuous) {
            deletedGhostBlocks.remove(pos);
        }
        BlockState current = level.getBlockState(pos);
        SurfBlock previous = ghostBlocks.get(pos);
        if (current.equals(state)) {
            return false;
        }
        if (!level.setBlock(pos, state, 18)) {
            return false;
        }
        BlockState original = previous != null && current.equals(previous.placedState) ? previous.originalState : current;
        if (state.equals(original)) {
            ghostBlocks.remove(pos);
        } else {
            ghostBlocks.put(pos.immutable(), new SurfBlock(original, state));
            if (ghostBlocks.size() > MAX_TRACKED_GHOST_BLOCKS) {
                ghostBlocks.pollFirstEntry();
            }
        }
        return true;
    }

    private static @Nullable SurfBlock ownedGhost(ClientLevel level, BlockPos pos) {
        if (ghostLevel != level) {
            return null;
        }
        SurfBlock block = ghostBlocks.get(pos);
        if (block != null && !level.getBlockState(pos).equals(block.placedState)) {
            ghostBlocks.remove(pos);
            return null;
        }
        return block;
    }

    public static boolean isGhostBlockInteraction() {
        Minecraft client = Minecraft.getInstance();
        return ghostUseHeld || (client.level != null && client.hitResult instanceof BlockHitResult hit
            && hit.getType() == HitResult.Type.BLOCK
            && ownedGhost(client.level, hit.getBlockPos()) != null);
    }

    public static boolean onRightClickGhostBlock() {
        Minecraft client = Minecraft.getInstance();
        if (ghostUseHeld) {
            return true;
        }
        ClientLevel level = client.level;
        if (level == null || client.player == null || !(client.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos pos = hit.getBlockPos();
        SurfBlock block = ownedGhost(level, pos);
        if (block == null) {
            return false;
        }
        ghostUseHeld = true;
        Entity root = client.player.getRootVehicle();
        Surf activeSurf = surf;
        boolean descend = activeLevel == level && activeSurf != null && isSurfSupportClick(level, activeSurf, root, pos, block.placedState);
        if (descend) {
            int targetY = pos.getY() - 1;
            if (!level.isInWorldBounds(new BlockPos(root.getBlockX(), targetY, root.getBlockZ()))) {
                ClientCommandHelper.sendError(ComponentUtils.fromMessage(OUT_OF_WORLD_EXCEPTION.create().getRawMessage()));
                return true;
            }
            Integer previousFixedY = activeSurf.yLevel;
            activeSurf.descent = new SurfDescent(root, targetY, previousFixedY, activeSurf.automaticY);
            activeSurf.support = null;
            activeSurf.lastSupport = null;
            if (activeSurf.yLevel != null) {
                activeSurf.yLevel = targetY;
            } else {
                activeSurf.automaticY = targetY;
            }
        }
        removeOwnedGhost(level, pos, block, descend);
        if (descend) {
            onTick(client, true);
        }
        return true;
    }

    private static boolean isSurfSupportClick(ClientLevel level, Surf activeSurf, Entity root, BlockPos pos, BlockState state) {
        if (activeSurf.descent != null && activeSurf.descent.entity == root && pos.getY() == activeSurf.descent.targetY) {
            return true;
        }
        AABB feet = root.getBoundingBox();
        for (AABB shape : state.getCollisionShape(level, pos, CollisionContext.of(root)).toAabbs()) {
            AABB surface = shape.move(pos.getX(), pos.getY(), pos.getZ());
            if (Math.abs(surface.maxY - feet.minY) <= SUPPORT_CLICK_TOLERANCE + SUPPORT_EPSILON
                && surface.maxX > feet.minX + SUPPORT_EPSILON && surface.minX < feet.maxX - SUPPORT_EPSILON
                && surface.maxZ > feet.minZ + SUPPORT_EPSILON && surface.minZ < feet.maxZ - SUPPORT_EPSILON) {
                return true;
            }
        }
        return false;
    }

    private static void removeOwnedGhost(ClientLevel level, BlockPos pos, SurfBlock block, boolean supportDescent) {
        double releaseHeight = pos.getY() + 1;
        var collision = block.placedState.getCollisionShape(level, pos);
        if (!collision.isEmpty()) {
            releaseHeight = pos.getY() + collision.bounds().maxY;
        }
        Minecraft client = Minecraft.getInstance();
        if (!supportDescent && client.level == level && client.player != null) {
            releaseHeight = Math.max(releaseHeight, client.player.getRootVehicle().getBoundingBox().minY);
        }
        ghostBlocks.remove(pos);
        if (activeLevel == level && surf != null) {
            surf.blocks.remove(pos);
        }
        level.setBlock(pos, block.originalState, 18);
        deletedGhostBlocks.put(pos.immutable(), releaseHeight);
        if (deletedGhostBlocks.size() > MAX_TRACKED_GHOST_BLOCKS) {
            deletedGhostBlocks.pollFirstEntry();
        }
    }

    public static void onServerBlockUpdate(ClientLevel level, BlockPos pos, BlockState serverState) {
        if (ghostLevel == level) {
            SurfBlock previous = ghostBlocks.get(pos);
            if (previous != null) {
                refreshGhostOverlay(level, pos, previous, serverState);
            }
        }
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
        if (ghostLevel == level) {
            var overlays = ghostBlocks.entrySet().stream()
                .filter(entry -> isInChunk(entry.getKey(), chunk)).toList();
            for (var entry : overlays) {
                refreshGhostOverlay(level, entry.getKey(), entry.getValue(), level.getBlockState(entry.getKey()));
            }
        }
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

    private static void refreshGhostOverlay(ClientLevel level, BlockPos pos, SurfBlock previous, BlockState serverState) {
        if (serverState.equals(previous.placedState) || deletedGhostBlocks.containsKey(pos)) {
            ghostBlocks.remove(pos);
            if (activeLevel == level && surf != null) {
                surf.blocks.remove(pos);
            }
            return;
        }
        SurfBlock updated = new SurfBlock(serverState, previous.placedState);
        ghostBlocks.put(pos.immutable(), updated);
        if (activeLevel == level && surf != null && surf.blocks.containsKey(pos)) {
            surf.blocks.put(pos.immutable(), updated);
        }
        Minecraft client = Minecraft.getInstance();
        if (client.level == level && client.player != null
            && !isSafeSurfPlacement(level, pos, previous.placedState, surfOccupants(client.player.getRootVehicle()))) {
            // Old trails can overlap a newly teleported player. Defer those overlays until the space is clear.
            if (level.getBlockState(pos).equals(previous.placedState)) {
                level.setBlock(pos, serverState, 18);
            }
            return;
        }
        if (!level.getBlockState(pos).equals(previous.placedState)) {
            level.setBlock(pos, previous.placedState, 18);
        }
    }

    private static void refreshSurfAfterServerUpdate(ClientLevel level) {
        Minecraft client = Minecraft.getInstance();
        if (client.isSameThread() && client.level == level) {
            onTick(client, true);
        }
    }

    private static boolean isInChunk(BlockPos pos, ChunkPos chunk) {
        return pos.getX() >= chunk.getMinBlockX() && pos.getX() <= chunk.getMaxBlockX()
            && pos.getZ() >= chunk.getMinBlockZ() && pos.getZ() <= chunk.getMaxBlockZ();
    }

    private static void onTick(Minecraft client, boolean beforeMovement) {
        if (beforeMovement && !client.options.keyUse.isDown()) {
            ghostUseHeld = false;
        }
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
        Entity root = client.player.getRootVehicle();
        // Re-enable higher rows during an ascent, never merely because a fall has not reached them yet.
        if ((surf == null || surf.descent == null) && root.getDeltaMovement().y > 0) {
            double feetY = root.getBoundingBox().minY;
            deletedGhostBlocks.entrySet().removeIf(entry -> feetY > entry.getValue() + SUPPORT_EPSILON);
        }
        if (surf != null) {
            updateSurfDescent(level, surf, root);
            if (surf.descent == null) {
                recoverSurfContact(level, surf, root);
            }
            List<SurfOccupant> occupants = surfOccupants(root);
            clearIntersectingSurfBlocks(level, surf, occupants);
            replaceSurfDisk(level, surfCenter(level, surf, root), surf, occupants, root);
            if (root != client.player) {
                replaceSurfFootprint(level, root.getBoundingBox(), surf, occupants, root);
            }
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

    public static void beforeSurfVehicleTick(Entity entity) {
        Minecraft client = Minecraft.getInstance();
        if (surf != null && activeLevel == entity.level() && client.player != null && client.player.getRootVehicle() == entity) {
            onTick(client, true);
        }
    }

    public static void beforeSurfMove(Entity entity, Vec3 movement) {
        Minecraft client = Minecraft.getInstance();
        Surf activeSurf = surf;
        if (activeSurf == null || activeLevel != entity.level() || client.level != activeLevel || client.player == null
            || client.player.getRootVehicle() != entity || activeSurf.anchor == null) {
            return;
        }
        if (Math.abs(movement.x) + Math.abs(movement.z) <= SUPPORT_EPSILON
            || Math.abs(movement.x) > MAX_OFFSET || Math.abs(movement.z) > MAX_OFFSET) {
            return;
        }
        AABB destination = entity.getBoundingBox().move(movement.x, 0, movement.z);
        BlockPos anchor = activeSurf.anchor;
        if (entity == client.player && destination.maxX > anchor.getX() + SUPPORT_EPSILON
            && destination.minX < anchor.getX() + 1 - SUPPORT_EPSILON
            && destination.maxZ > anchor.getZ() + SUPPORT_EPSILON
            && destination.minZ < anchor.getZ() + 1 - SUPPORT_EPSILON) {
            return;
        }
        // Prepare the actual movement corridor before collision resolution, without changing its computed velocity.
        AABB swept = entity.getBoundingBox().expandTowards(movement.x, 0, movement.z);
        replaceSurfFootprint(Objects.requireNonNull(client.level), swept, activeSurf, surfOccupants(entity), entity);
    }

    private static List<SurfOccupant> surfOccupants(Entity root) {
        return root.getSelfAndPassengers()
            .map(entity -> new SurfOccupant(surfOccupantBounds(root, entity), CollisionContext.of(entity)))
            .filter(occupant -> occupant.bounds.getYsize() > 2 * SUPPORT_EPSILON)
            .map(occupant -> new SurfOccupant(occupant.bounds.deflate(SUPPORT_EPSILON), occupant.context))
            .toList();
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
        } else {
            activeSurf.automaticY = null;
        }
        activeSurf.anchorEntity = root;
        int y;
        if (activeSurf.descent != null) {
            y = activeSurf.descent.targetY;
        } else if (activeSurf.yLevel != null) {
            y = activeSurf.yLevel;
        } else {
            int candidate = automaticSurfY(level, activeSurf.replacement.state, root, x, z);
            if (activeSurf.automaticY != null && candidate < activeSurf.automaticY - MAX_SUPPORT_RECOVERY) {
                // Recovery may have been blocked or its old support unloaded; large drops still resynchronise.
                activeSurf.automaticY = null;
            }
            // Only an ascent or an explicit right-click changes the retained support row.
            y = activeSurf.automaticY == null ? candidate : Math.max(candidate, activeSurf.automaticY);
            activeSurf.automaticY = y;
        }
        activeSurf.anchor = new BlockPos(x, y, z);
        return activeSurf.anchor;
    }

    private static void updateSurfDescent(ClientLevel level, Surf activeSurf, Entity root) {
        SurfDescent descent = activeSurf.descent;
        if (descent == null) {
            return;
        }
        if (descent.entity != root) {
            activeSurf.descent = null;
            activeSurf.support = null;
            return;
        }
        BlockPos anchor = activeSurf.anchor;
        int x = anchor == null ? root.getBlockX() : anchor.getX();
        int z = anchor == null ? root.getBlockZ() : anchor.getZ();
        BlockPos target = new BlockPos(x, descent.targetY, z);
        var shape = activeSurf.replacement.state.getCollisionShape(level, target, CollisionContext.of(root));
        double targetTop = target.getY() + (shape.isEmpty() ? 1 : shape.bounds().maxY);
        if (root.getBoundingBox().minY <= targetTop + SUPPORT_EPSILON) {
            activeSurf.descent = null;
            return;
        }
        double drop = Math.max(0, root.getBoundingBox().minY - targetTop);
        List<Entity> riders = root.getSelfAndPassengers()
            .filter(entity -> surfOccupantBounds(root, entity).getYsize() > 2 * SUPPORT_EPSILON)
            .toList();
        List<SurfOccupant> corridor = riders.stream()
            .map(entity -> new SurfOccupant(surfOccupantBounds(root, entity).expandTowards(0, -drop, 0).deflate(SUPPORT_EPSILON), CollisionContext.of(entity)))
            .toList();
        List<BlockPos> obstructing = new ArrayList<>();
        for (var entry : ghostBlocks.entrySet()) {
            if (isLoaded(level, entry.getKey()) && level.getBlockState(entry.getKey()).equals(entry.getValue().placedState)
                && !isSafeSurfPlacement(level, entry.getKey(), entry.getValue().placedState, corridor)) {
                obstructing.add(entry.getKey());
            }
        }
        for (BlockPos pos : obstructing) {
            SurfBlock block = ownedGhost(level, pos);
            if (block != null) {
                removeOwnedGhost(level, pos, block, true);
            }
        }
        for (int i = 0; i < riders.size(); i++) {
            if (level.getBlockCollisions(riders.get(i), corridor.get(i).bounds).iterator().hasNext()) {
                // Removing an overlay cannot lower the player through the real terrain beneath it.
                activeSurf.descent = null;
                activeSurf.support = null;
                activeSurf.yLevel = descent.previousFixedY;
                activeSurf.automaticY = descent.previousAutomaticY;
                return;
            }
        }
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
        // The last validated contact survives a chunk replacement or a temporarily missing physical floor.
        SurfSupport support = activeSurf.support == null ? activeSurf.lastSupport : activeSurf.support;
        if (support == null || support.entity != root || deletedGhostBlocks.containsKey(support.pos)) {
            return;
        }
        AABB body = root.getBoundingBox();
        AABB surface = support.surface;
        double rise = surface.maxY - body.minY;
        if (rise > MAX_SUPPORT_RECOVERY) {
            // A large relocation starts a new platform instead of pulling the player back to the old height.
            activeSurf.automaticY = null;
            activeSurf.support = null;
            activeSurf.lastSupport = null;
            return;
        }
        if (rise <= SUPPORT_EPSILON) {
            return;
        }
        List<Entity> occupants = root.getSelfAndPassengers().toList();
        for (Entity occupant : occupants) {
            AABB bounds = surfOccupantBounds(root, occupant);
            if (bounds.getYsize() <= 2 * SUPPORT_EPSILON) {
                continue;
            }
            AABB recovered = bounds.move(0, rise, 0).deflate(SUPPORT_EPSILON);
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

    private static AABB surfOccupantBounds(Entity root, Entity occupant) {
        AABB bounds = occupant.getBoundingBox();
        if (occupant != root && bounds.minY < root.getBoundingBox().minY) {
            // Vehicle physics uses the hull for support; normal seated feet can extend below it.
            return new AABB(bounds.minX, Math.min(bounds.maxY, root.getBoundingBox().minY), bounds.minZ,
                bounds.maxX, bounds.maxY, bounds.maxZ);
        }
        return bounds;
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
        activeSurf.support = null;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz <= radius * radius) {
                    replaceSurfBlock(level, center.offset(dx, 0, dz), activeSurf, occupants, root);
                }
            }
        }
    }

    private static void replaceSurfFootprint(ClientLevel level, AABB footprint, Surf activeSurf, List<SurfOccupant> occupants, Entity root) {
        if (activeSurf.anchor == null) {
            return;
        }
        int y = activeSurf.anchor.getY();
        for (int x = Mth.floor(footprint.minX + SUPPORT_EPSILON); x <= Mth.floor(footprint.maxX - SUPPORT_EPSILON); x++) {
            for (int z = Mth.floor(footprint.minZ + SUPPORT_EPSILON); z <= Mth.floor(footprint.maxZ - SUPPORT_EPSILON); z++) {
                replaceSurfBlock(level, new BlockPos(x, y, z), activeSurf, occupants, root);
            }
        }
    }

    private static void replaceSurfBlock(ClientLevel level, BlockPos pos, Surf activeSurf, List<SurfOccupant> occupants, Entity root) {
        BlockState state = activeSurf.replacement.state;
        if (!isLoaded(level, pos) || deletedGhostBlocks.containsKey(pos) || !isSafeSurfPlacement(level, pos, state, occupants)) {
            return;
        }
        if (!level.getBlockState(pos).equals(state) && !writeGhostBlock(level, pos, state, true)) {
            return;
        }
        SurfBlock tracked = ghostBlocks.get(pos);
        if (tracked == null) {
            activeSurf.blocks.remove(pos);
        } else {
            activeSurf.blocks.put(pos, tracked);
            if (activeSurf.blocks.size() > MAX_TRACKED_SURF_BLOCKS) {
                activeSurf.blocks.pollFirstEntry();
            }
        }
        rememberSurfSupport(level, activeSurf, root, pos, state);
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
                activeSurf.lastSupport = activeSurf.support;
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
                SurfBlock tracked = ghostBlocks.remove(pos);
                if (tracked != null && level.getBlockState(pos).equals(tracked.placedState)) {
                    level.setBlock(pos, tracked.originalState, 18);
                }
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
            writeGhostBlock(level, pos, state, true);
        }
    }
}
