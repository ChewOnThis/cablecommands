package net.earthcomputer.clientcommands.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import static net.earthcomputer.clientcommands.gametest.ClientCommandsClientGameTest.*;

@SuppressWarnings("UnstableApiUsage")
final class CustomCommandTests {
    @TestCase
    private static void testSurfJumpNeverPlacesInsidePlayer(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var originalPosition = player.position();
            try {
                player.setPos(0.5, PLAYER_Y, 0.5);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                for (double jumpHeight : new double[] {0.42, 0.8, 1.05, 0.42}) {
                    player.setPos(0.5, PLAYER_Y + jumpHeight, 0.5);
                    player.setDeltaMovement(0, 0, 0);
                    tickSurf(client);
                    assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
                }
            } finally {
                player.connection.sendCommand("cghostblock stop");
                player.setPos(originalPosition);
            }
        })));
    }

    @TestCase
    private static void testSurfContinuouslyFollowsHeightWhileSprinting(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            var originalPosition = player.position();
            try {
                player.setPos(0.5, PLAYER_Y, 0.5);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                tickSurf(client);
                for (double[] step : new double[][] {{0.5, 0.42, 0.5}, {1.0, 0.8, 0.8}, {1.5, 1.05, 1.1}, {2.0, 1.6, 1.4}, {2.5, 2.05, 1.7}}) {
                    player.setPos(step[0], PLAYER_Y + step[1], step[2]);
                    player.setDeltaMovement(0, 0, 0);
                    tickSurf(client);
                    assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);

                    var bounds = player.getBoundingBox();
                    int supportY = (int) Math.floor(bounds.minY + 1.0E-7) - 1;
                    boolean foundSupport = false;
                    for (int x = -1; x <= 4; x++) {
                        for (int z = -1; z <= 3; z++) {
                            if (level.getBlockState(new BlockPos(x, supportY, z)).is(Blocks.BLUE_ICE)
                                && x + 1 > bounds.minX && x < bounds.maxX && z + 1 > bounds.minZ && z < bounds.maxZ) {
                                foundSupport = true;
                            }
                        }
                    }
                    assertTrue(foundSupport, () -> "Surf stopped following the player's height or sprinting footprint at " + player.position());
                }
                assertEquals(PLAYER_Y + 2, (int) Math.floor(player.getBoundingBox().minY + 1.0E-7),
                    () -> "Ascending fixture did not gain two block levels");
                assertTrue(level.getBlockState(SPAWN_POS.below()).is(Blocks.BLUE_ICE),
                    () -> "Surf removed an earlier ice trail that no longer intersects the player");
            } finally {
                player.connection.sendCommand("cghostblock stop");
                player.setPos(originalPosition);
            }
        })));
    }

    @TestCase
    private static void testSurfKeepsOneBlockAcrossOverlappingCorner(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            var originalPosition = player.position();
            try {
                player.setPos(0.9, PLAYER_Y, 0.9);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                // Every position still overlaps the initial support cell, including the exact four-cell boundary.
                for (double[] position : new double[][] {{0.9, 0.9}, {1.1, 0.9}, {1.1, 1.1}, {0.9, 1.1}, {1.0, 1.0}}) {
                    player.setPos(position[0], PLAYER_Y, position[1]);
                    player.setDeltaMovement(0, 0, 0);
                    tickSurf(client);
                    int iceCount = 0;
                    for (int x = 0; x <= 1; x++) {
                        for (int z = 0; z <= 1; z++) {
                            if (level.getBlockState(new BlockPos(x, GRASS_Y, z)).is(Blocks.BLUE_ICE)) {
                                iceCount++;
                            }
                        }
                    }
                    assertEquals(1, iceCount, () -> "Surf accumulated blocks while the original cell still supported the player");
                    assertTrue(level.getBlockState(new BlockPos(0, GRASS_Y, 0)).is(Blocks.BLUE_ICE), () -> "Surf changed its support cell at a corner");
                    assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
                }
            } finally {
                player.connection.sendCommand("cghostblock stop");
                player.setPos(originalPosition);
            }
        })));
    }

    @TestCase
    private static void testSurfRejectsBodyHeightAndTallCollision(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            player.setPos(0.5, PLAYER_Y, 0.5);
            player.setDeltaMovement(0, 0, 0);
            player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice " + PLAYER_Y);
            tickSurf(client);
            assertTrue(level.getBlockState(SPAWN_POS).isAir(), () -> "Fixed surf height placed a full block inside the player");
            assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);

            player.connection.sendCommand("cghostblock surf 1 minecraft:oak_fence " + GRASS_Y);
            tickSurf(client);
            assertTrue(!level.getBlockState(SPAWN_POS.below()).is(Blocks.OAK_FENCE), () -> "Surf ignored the fence collision extending above its cell");
            assertGhostClearsRiders(client, player, Blocks.OAK_FENCE);
        })));
    }

    @TestCase
    private static void testSurfAllowsWaterWithoutCollision(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            player.setPos(0.5, PLAYER_Y, 0.5);
            player.setDeltaMovement(0, 0, 0);
            player.connection.sendCommand("cghostblock surf 1 minecraft:water " + PLAYER_Y);
            tickSurf(client);
            assertTrue(level.getBlockState(SPAWN_POS).is(Blocks.WATER), () -> "Collision protection prevented non-colliding surf water");
            assertGhostClearsRiders(client, player, Blocks.WATER);
        })));
    }

    @TestCase
    private static void testSurfClearsBoatAndAllRiders(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            var originalPosition = player.position();
            var boat = Objects.requireNonNull(EntityTypes.OAK_BOAT.create(level, EntitySpawnReason.COMMAND));
            var secondRider = Objects.requireNonNull(EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND));
            // These client-only fixtures are never added to the level, which normally assigns their IDs.
            boat.setId(2_000_000_001);
            secondRider.setId(2_000_000_002);
            try {
                boat.setPos(0.5, PLAYER_Y + 0.42, 0.5);
                assertTrue(player.startRiding(boat, true, true), () -> "Player failed to mount the boat fixture");
                assertTrue(secondRider.startRiding(boat, true, true), () -> "Second rider failed to mount the boat fixture");
                boat.positionRider(player);
                boat.positionRider(secondRider);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                tickSurf(client);
                assertGhostClearsRiders(client, boat, Blocks.BLUE_ICE);

                // This cell is above the hull, but passes through the seated passengers.
                BlockPos riderCell = new BlockPos(0, PLAYER_Y + 1, 0);
                var riderCellBounds = Blocks.BLUE_ICE.defaultBlockState().getCollisionShape(level, riderCell).bounds()
                    .move(riderCell.getX(), riderCell.getY(), riderCell.getZ());
                assertTrue(!riderCellBounds.intersects(boat.getBoundingBox()), () -> "Rider fixture cell also intersects the hull");
                assertTrue(riderCellBounds.intersects(player.getBoundingBox()) || riderCellBounds.intersects(secondRider.getBoundingBox()),
                    () -> "Rider fixture cell does not exercise passenger clearance");
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice " + riderCell.getY());
                tickSurf(client);
                assertTrue(level.getBlockState(riderCell).isAir(), () -> "Fixed surf height placed a block through a seated rider");
                assertGhostClearsRiders(client, boat, Blocks.BLUE_ICE);
            } finally {
                player.connection.sendCommand("cghostblock stop");
                player.stopRiding();
                secondRider.stopRiding();
                player.setPos(originalPosition);
            }
        })));
    }

    @TestCase
    private static void testCircleAtNegativeY(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> {
            BlockPos surface = SPAWN_POS.below();
            runClientCommand(context, "cghostblock circle 1 minecraft:blue_ice");
            waitForBlock(context, surface, Blocks.BLUE_ICE);
            assertClientBlock(context, surface.below(), Blocks.DIRT);
            assertClientBlock(context, surface.east(), Blocks.GRASS_BLOCK);
            assertEquals(Blocks.GRASS_BLOCK.defaultBlockState(), singleplayerContext.getServer().computeOnServer(_ ->
                singleplayerContext.getConnection().getServerLevel().getBlockState(surface)), () -> "Ghost circle changed the server terrain");
        }));
    }

    @TestCase
    private static void testCirclePreservesRelatedPartialBlocks(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> {
            Map<BlockPos, Block> preserved = Map.of(
                new BlockPos(2, GRASS_Y, 0), Blocks.PALE_OAK_STAIRS,
                new BlockPos(-2, GRASS_Y, 0), Blocks.PALE_OAK_SLAB,
                new BlockPos(0, GRASS_Y, 2), Blocks.PALE_OAK_FENCE,
                new BlockPos(0, GRASS_Y, -2), Blocks.TUFF_WALL,
                new BlockPos(3, GRASS_Y, 0), Blocks.GLASS_PANE,
                new BlockPos(-3, GRASS_Y, 0), Blocks.COPPER_TRAPDOOR.asList().getFirst()
            );
            preserved.forEach((pos, block) -> setBlock(singleplayerContext, pos, block));
            BlockPos plantSurface = new BlockPos(1, GRASS_Y, 1);
            setBlock(singleplayerContext, plantSurface.above(), Blocks.SHORT_GRASS);
            singleplayerContext.getConnection().waitForClientboundPackets();
            withCleanup(context, singleplayerContext, () -> {
                runClientCommand(context, "cghostblock circle 9 minecraft:blue_ice");
                waitForBlock(context, plantSurface, Blocks.BLUE_ICE);
                assertClientBlock(context, plantSurface.above(), Blocks.SHORT_GRASS);
                assertClientBlock(context, SPAWN_POS.below(2), Blocks.DIRT);
                preserved.forEach((pos, block) -> assertClientBlock(context, pos, block));
            });
        });
    }

    @TestCase
    private static void testSurfResetsExplicitHeightAndStops(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> {
            BlockPos explicitSurface = new BlockPos(0, GRASS_Y + 5, 0);
            runClientCommand(context, "cghostblock surf 1 minecraft:blue_ice " + explicitSurface.getY());
            waitForBlock(context, explicitSurface, Blocks.BLUE_ICE);
            BlockPos feetSurface = SPAWN_POS.below();
            runClientCommand(context, "cghostblock surf 1 minecraft:slime_block");
            waitForBlock(context, feetSurface, Blocks.SLIME_BLOCK);
            assertClientBlock(context, explicitSurface, Blocks.BLUE_ICE);
            runClientCommand(context, "cghostblock stop");
            context.runOnClient(client -> Objects.requireNonNull(client.level).setBlock(feetSurface, Blocks.GRASS_BLOCK.defaultBlockState(), 18));
            context.waitTicks(3);
            assertClientBlock(context, feetSurface, Blocks.GRASS_BLOCK);
        }));
    }

    @TestCase
    private static void testBlockContrailBehindAndStops(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> {
            rotate(singleplayerContext, 0, 0);
            singleplayerContext.getConnection().waitForClientboundPackets();
            runClientCommand(context, "cghostblock contrail 1 minecraft:gold_block 3 0");
            BlockPos behind = new BlockPos(0, PLAYER_Y, -3);
            waitForBlock(context, behind, Blocks.GOLD_BLOCK);
            assertClientBlock(context, new BlockPos(0, PLAYER_Y, 3), Blocks.AIR);
            runClientCommand(context, "cghostblock stop");
            context.runOnClient(client -> Objects.requireNonNull(client.level).setBlock(behind, Blocks.AIR.defaultBlockState(), 18));
            context.waitTicks(3);
            assertClientBlock(context, behind, Blocks.AIR);
        }));
    }

    @TestCase
    private static void testParticleSpawningAndStacking(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> {
            try {
                clearChat(context);
                runClientCommand(context, "cparticle minecraft:smoke");
                assertTrue(chatContains(context, "commands.cparticle.success"), () -> "Normal upstream particle spawning was lost");
                clearChat(context);
                runClientCommand(context, "cparticle contrail minecraft:flame 2 0.5 0.1 0.1 0.1 0.01 3 with minecraft:smoke 3 0.5 0.2 0.2 0.2 0.01 2 force");
                assertEquals(2, findTranslationArg(context, "commands.cparticle.contrail.added", 0), () -> "Both contrail segments must be added");
                clearChat(context);
                runClientCommand(context, "cparticle contrail minecraft:smoke 2 0 0 0 0 0 0 force with minecraft:flame -2 1 0 0 0 0 1 normal");
                assertEquals(2, findTranslationArg(context, "commands.cparticle.contrail.added", 0), () -> "Mixed force and normal segments must parse");
            } finally {
                runClientCommand(context, "cparticle stopContrail");
            }
        });
    }

    @TestCase
    private static void testParticleChainIsAtomic(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> {
            try {
                runClientCommand(context, "cparticle stopContrail");
                clearChat(context);
                runClientCommand(context, "cparticle contrail minecraft:smoke 2 0 0 0 0 0 1 with invalid:not_a_particle 0 0 0 0 0 0 1");
                assertTrue(!chatContains(context, "commands.cparticle.contrail.added"), () -> "Invalid chains must not add an earlier segment");
                String segment = "minecraft:smoke 0 0 0 0 0 0 0";
                for (int i = 0; i < 8; i++) {
                    runClientCommand(context, "cparticle contrail " + String.join(" with ", Collections.nCopies(4, segment)));
                }
                clearChat(context);
                runClientCommand(context, "cparticle contrail " + segment);
                assertTrue(chatContains(context, "commands.cparticle.contrail.limit"), () -> "Active trail limit must reject further additions");
            } finally {
                runClientCommand(context, "cparticle stopContrail");
            }
        });
    }

    private static void waitForBlock(ClientGameTestContext context, BlockPos pos, Block block) {
        context.waitFor(client -> Objects.requireNonNull(client.level).getBlockState(pos).is(block), 20);
    }

    private static void tickSurf(Minecraft client) {
        // Run the production tick callback before physics or a server correction changes the precise fixture position.
        ClientTickEvents.END_CLIENT_TICK.invoker().onEndTick(client);
    }

    private static void assertGhostClearsRiders(Minecraft client, Entity root, Block ghostBlock) {
        var level = Objects.requireNonNull(client.level);
        var riders = root.getPassengersAndSelf().toList();
        for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-2, GRASS_Y - 1, -2), new BlockPos(3, PLAYER_Y + 5, 3))) {
            BlockState state = level.getBlockState(pos);
            if (!state.is(ghostBlock)) {
                continue;
            }
            for (var shapeBox : state.getCollisionShape(level, pos).toAabbs()) {
                var collision = shapeBox.move(pos.getX(), pos.getY(), pos.getZ());
                for (Entity rider : riders) {
                    assertTrue(!collision.intersects(rider.getBoundingBox().deflate(1.0E-7)),
                        () -> "Surf collision intersects " + rider.getType() + " at " + pos);
                }
            }
        }
    }

    private static void assertClientBlock(ClientGameTestContext context, BlockPos pos, Block block) {
        assertTrue(context.computeOnClient(client -> Objects.requireNonNull(client.level).getBlockState(pos).is(block)), () -> "Expected " + block + " at " + pos);
    }

    private static void withCleanup(ClientGameTestContext context, TestSingleplayerContext singleplayerContext, Runnable action) {
        Map<BlockPos, BlockState> original = singleplayerContext.getServer().computeOnServer(_ -> {
            Map<BlockPos, BlockState> states = new HashMap<>();
            for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-6, GRASS_Y - 3, -6), new BlockPos(6, PLAYER_Y + 8, 6))) {
                states.put(pos.immutable(), singleplayerContext.getConnection().getServerLevel().getBlockState(pos));
            }
            return states;
        });
        try {
            action.run();
        } finally {
            runClientCommand(context, "cghostblock stop");
            context.runOnClient(client -> original.forEach((pos, state) -> Objects.requireNonNull(client.level).setBlock(pos, state, 18)));
        }
    }
}
