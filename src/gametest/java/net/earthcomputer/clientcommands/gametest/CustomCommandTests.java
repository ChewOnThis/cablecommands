package net.earthcomputer.clientcommands.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;

import static net.earthcomputer.clientcommands.gametest.ClientCommandsClientGameTest.*;

@SuppressWarnings("UnstableApiUsage")
final class CustomCommandTests {
    private static final int AIRBORNE_FEET_Y = 80;
    private static final BlockPos AIRBORNE_SUPPORT = new BlockPos(0, AIRBORNE_FEET_Y - 1, 0);

    @TestCase
    private static void testSurfIdleAboveAirFor120PhysicsTicks(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            // Real movement ticks must keep a platform stable when no real terrain can conceal a lost support block.
            for (int sample = 0; sample < 20; sample++) {
                context.waitTicks(6);
                assertAirborneSurfStable(context);
            }
        }));
    }

    @TestCase
    private static void testSurfRecoversSmallSupportJitter(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            for (double jitter : new double[] {0.001, 0.01, 0.04}) {
                context.runOnClient(client -> {
                    var player = Objects.requireNonNull(client.player);
                    player.setPos(0.5, AIRBORNE_FEET_Y - jitter, 0.5);
                    player.setDeltaMovement(0, -0.08, 0);
                    tickSurfStart(client);
                    assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE),
                        () -> "Small support jitter removed the existing platform");
                    assertTrue(Math.abs(player.getBoundingBox().minY - AIRBORNE_FEET_Y) < 1.0E-6,
                        () -> "Small support jitter was not recovered before physics: " + player.position());
                    assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
                });
                context.waitTicks(6);
                assertAirborneSurfStable(context);
            }
        }));
    }

    @TestCase
    private static void testSurfRestartPreservesSupportDuringTinyJitter(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                var level = Objects.requireNonNull(client.level);
                // The old support still overlaps the footbox across both integer boundaries.
                player.setPos(1.1, AIRBORNE_FEET_Y - 1.0E-6, 1.1);
                player.setDeltaMovement(0, -0.08, 0);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                tickSurfStart(client);
                assertTrue(Math.abs(player.getBoundingBox().minY - AIRBORNE_FEET_Y) < 1.0E-7,
                    () -> "Reissuing surf lost contact recovery for its current support");
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE), () -> "Reissuing surf removed its previous support cell");
                int iceCount = 0;
                for (int x = 0; x <= 1; x++) {
                    for (int z = 0; z <= 1; z++) {
                        if (level.getBlockState(new BlockPos(x, AIRBORNE_FEET_Y - 1, z)).is(Blocks.BLUE_ICE)) {
                            iceCount++;
                        }
                    }
                }
                assertEquals(1, iceCount, () -> "Reissuing surf lost its stable corner anchor");
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below()).isAir(), () -> "Reissuing surf created a lower platform row");
                assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
            });
            context.waitTicks(20);
            assertAirborneSurfStable(context);
        }));
    }

    @TestCase
    private static void testSurfBottomSlabKeepsItsCollisionHeight(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            runClientCommand(context, "cghostblock surf 1 minecraft:oak_slab[type=bottom]");
            context.waitTicks(10);
            for (int sample = 0; sample < 6; sample++) {
                context.waitTicks(5);
                assertAirborneSlabStable(context);
            }

            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.AIR);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.waitTicks(20);
            assertAirborneSlabStable(context);
            assertEquals(Blocks.AIR.defaultBlockState(), singleplayerContext.getServer().computeOnServer(_ ->
                singleplayerContext.getConnection().getServerLevel().getBlockState(AIRBORNE_SUPPORT)),
                () -> "Slab surf changed the server's support block");
        }));
    }

    @TestCase
    private static void testSurfRestoresServerUpdatesBeforePhysics(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            // Both packets are real server updates; AIR is the actual server state beneath a client-only platform.
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.AIR);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.waitTick();
            assertAirborneSurfStable(context);
            assertEquals(Blocks.AIR.defaultBlockState(), singleplayerContext.getServer().computeOnServer(_ ->
                singleplayerContext.getConnection().getServerLevel().getBlockState(AIRBORNE_SUPPORT)),
                () -> "Surf changed the server's air block");

            // Make the phase requirement deterministic even if packet delivery happened just before an END tick.
            context.runOnClient(client -> {
                Objects.requireNonNull(client.level).setBlock(AIRBORNE_SUPPORT, Blocks.AIR.defaultBlockState(), 18);
                tickSurfStart(client);
                assertTrue(client.level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE),
                    () -> "Surf waited until after movement physics to restore its current support");
            });
            context.waitTicks(20);
            assertAirborneSurfStable(context);
        }));
    }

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
        runTest(context, singleplayerContext, () -> withCleanup(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            var originalPosition = player.position();
            float originalYaw = player.getYRot();
            try {
                player.setPos(0.5, PLAYER_Y, 0.5);
                // yaw, expected positive-distance X offset, expected positive-distance Z offset
                for (double[] facing : new double[][] {{0, 0, -3}, {90, 3, 0}, {-90, -3, 0}, {180, 0, 3}}) {
                    player.setYRot((float) facing[0]);
                    for (int sign : new int[] {1, -1}) {
                        BlockPos expected = BlockPos.containing(0.5 + sign * facing[1], PLAYER_Y, 0.5 + sign * facing[2]);
                        BlockPos opposite = BlockPos.containing(0.5 - sign * facing[1], PLAYER_Y, 0.5 - sign * facing[2]);
                        level.setBlock(expected, Blocks.AIR.defaultBlockState(), 18);
                        level.setBlock(opposite, Blocks.AIR.defaultBlockState(), 18);
                        player.connection.sendCommand("cghostblock contrail 1 minecraft:gold_block " + sign * 3 + " 0");
                        tickSurf(client);
                        assertTrue(level.getBlockState(expected).is(Blocks.GOLD_BLOCK), () -> "Block contrail is on the wrong side for yaw " + facing[0] + " and distance " + sign * 3);
                        assertTrue(level.getBlockState(opposite).isAir(), () -> "Block contrail appeared at the opposite offset");
                        player.connection.sendCommand("cghostblock stop");
                        level.setBlock(expected, Blocks.AIR.defaultBlockState(), 18);
                        tickSurf(client);
                        assertTrue(level.getBlockState(expected).isAir(), () -> "Stopped block contrail placed another block");
                    }
                }
            } finally {
                player.connection.sendCommand("cghostblock stop");
                player.setPos(originalPosition);
                player.setYRot(originalYaw);
            }
        })));
    }

    @TestCase
    private static void testParticleContrailActualPositionsAtAllCardinalYaws(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var originalPosition = player.position();
            float originalYaw = player.getYRot();
            try {
                player.setPos(0.5, PLAYER_Y, 0.5);
                for (double[] facing : new double[][] {{0, 0, -3}, {90, 3, 0}, {-90, -3, 0}, {180, 0, 3}}) {
                    player.setYRot((float) facing[0]);
                    for (int sign : new int[] {1, -1}) {
                        player.connection.sendCommand("cparticle stopContrail");
                        client.particleEngine.clearParticles();
                        player.connection.sendCommand("cparticle contrail minecraft:end_rod " + sign * 3 + " 1 0 0 0 0 0 force");
                        tickSurf(client);
                        Queue<Particle> particles = pendingParticles(client.particleEngine);
                        assertEquals(1, particles.size(), () -> "Expected exactly one deterministic contrail particle");
                        var bounds = particles.element().getBoundingBox();
                        Vec3 actual = new Vec3((bounds.minX + bounds.maxX) / 2, bounds.minY, (bounds.minZ + bounds.maxZ) / 2);
                        Vec3 expected = new Vec3(0.5 + sign * facing[1], PLAYER_Y + 1, 0.5 + sign * facing[2]);
                        assertTrue(actual.distanceToSqr(expected) < 1.0E-10,
                            () -> "Particle contrail position " + actual + " differs from " + expected + " for yaw " + facing[0]);
                    }
                }
            } finally {
                player.connection.sendCommand("cparticle stopContrail");
                client.particleEngine.clearParticles();
                player.setPos(originalPosition);
                player.setYRot(originalYaw);
            }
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

    private static void tickSurfStart(Minecraft client) {
        ClientTickEvents.START_CLIENT_TICK.invoker().onStartTick(client);
    }

    @SuppressWarnings("unchecked")
    private static Queue<Particle> pendingParticles(ParticleEngine engine) {
        try {
            var field = ParticleEngine.class.getDeclaredField("particlesToAdd");
            field.setAccessible(true);
            return (Queue<Particle>) field.get(engine);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Cannot inspect newly emitted particle positions", e);
        }
    }

    private static void assertGhostClearsRiders(Minecraft client, Entity root, Block ghostBlock) {
        var level = Objects.requireNonNull(client.level);
        var riders = root.getPassengersAndSelf().toList();
        var allBounds = root.getBoundingBox();
        for (Entity rider : riders) {
            allBounds = allBounds.minmax(rider.getBoundingBox());
        }
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(allBounds.minX - 2, allBounds.minY - 2, allBounds.minZ - 2),
            BlockPos.containing(allBounds.maxX + 2, allBounds.maxY + 2, allBounds.maxZ + 2))) {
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

    private static void assertAirborneSurfStable(ClientGameTestContext context) {
        double feet = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
        assertTrue(Math.abs(feet - AIRBORNE_FEET_Y) < 1.0E-5, () -> "Idle surf descended from " + AIRBORNE_FEET_Y + " to " + feet);
        assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.BLUE_ICE);
        context.runOnClient(client -> assertGhostClearsRiders(client, Objects.requireNonNull(client.player), Blocks.BLUE_ICE));
    }

    private static void assertAirborneSlabStable(ClientGameTestContext context) {
        double feet = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
        assertTrue(Math.abs(feet - (AIRBORNE_FEET_Y - 0.5)) < 1.0E-5,
            () -> "Bottom-slab surf did not retain its half-block support height: " + feet);
        assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.OAK_SLAB);
        assertClientBlock(context, AIRBORNE_SUPPORT.below(), Blocks.AIR);
        context.runOnClient(client -> assertGhostClearsRiders(client, Objects.requireNonNull(client.player), Blocks.OAK_SLAB));
    }

    private static void withAirborneSurf(ClientGameTestContext context, TestSingleplayerContext singleplayerContext, Runnable action) {
        Map<BlockPos, BlockState> original = singleplayerContext.getServer().computeOnServer(_ -> {
            Map<BlockPos, BlockState> states = new HashMap<>();
            for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-2, AIRBORNE_FEET_Y - 3, -2), new BlockPos(2, AIRBORNE_FEET_Y + 4, 2))) {
                states.put(pos.immutable(), singleplayerContext.getConnection().getServerLevel().getBlockState(pos));
            }
            return states;
        });
        teleport(singleplayerContext, new Vec3(0.5, AIRBORNE_FEET_Y, 0.5));
        singleplayerContext.getConnection().waitForClientboundPackets();
        try {
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                player.setPos(0.5, AIRBORNE_FEET_Y, 0.5);
                player.setDeltaMovement(0, 0, 0);
                player.setOnGround(true);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                tickSurfStart(client);
                tickSurf(client);
            });
            assertAirborneSurfStable(context);
            action.run();
        } finally {
            runClientCommand(context, "cghostblock stop");
            singleplayerContext.getServer().runOnServer(_ -> original.forEach((pos, state) ->
                singleplayerContext.getConnection().getServerLevel().setBlock(pos, state, 18)));
            teleport(singleplayerContext, Vec3.atBottomCenterOf(SPAWN_POS));
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.runOnClient(client -> {
                original.forEach((pos, state) -> Objects.requireNonNull(client.level).setBlock(pos, state, 18));
                var player = Objects.requireNonNull(client.player);
                player.setPos(Vec3.atBottomCenterOf(SPAWN_POS));
                player.setDeltaMovement(0, 0, 0);
            });
        }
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
