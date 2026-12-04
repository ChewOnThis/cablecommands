package net.earthcomputer.clientcommands.gametest;

import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.earthcomputer.clientcommands.event.ClientLevelEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

import static net.earthcomputer.clientcommands.gametest.ClientCommandsClientGameTest.*;

@SuppressWarnings("UnstableApiUsage")
final class CustomCommandTests {
    private static final int AIRBORNE_FEET_Y = 80;
    private static final BlockPos AIRBORNE_SUPPORT = new BlockPos(0, AIRBORNE_FEET_Y - 1, 0);

    @TestCase
    private static void testSurfSurvives600IdleTicksWithRepeatedPacketCorrections(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            for (int cycle = 0; cycle < 20; cycle++) {
                sendBlockCorrections(singleplayerContext, AIRBORNE_SUPPORT);
                sendSectionCorrections(singleplayerContext, AIRBORNE_SUPPORT);
                if (cycle % 4 == 0) {
                    sendChunkCorrections(singleplayerContext, AIRBORNE_SUPPORT);
                }
                if (cycle % 5 == 0) {
                    teleport(singleplayerContext, new Vec3(0.5, AIRBORNE_FEET_Y - 0.01, 0.5));
                    singleplayerContext.getConnection().waitForClientboundPackets();
                }
                for (int sample = 0; sample < 6; sample++) {
                    context.waitTicks(5);
                    assertAirborneSurfStable(context);
                }
            }
        }));
    }

    @TestCase
    private static void testSurfRecoversCrossCellCorrectionButAllowsLargeDownwardTeleport(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            teleport(singleplayerContext, new Vec3(1.5, AIRBORNE_FEET_Y - 0.3, 0.5));
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.waitTicks(5);
            double recovered = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
            assertTrue(Math.abs(recovered - AIRBORNE_FEET_Y) < 1.0E-4,
                () -> "A medium server correction across the old support cell lowered surf: " + recovered);
            assertClientBlock(context, new BlockPos(1, AIRBORNE_FEET_Y - 1, 0), Blocks.BLUE_ICE);

            teleport(singleplayerContext, new Vec3(2.5, AIRBORNE_FEET_Y - 3.5, 0.5));
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.waitTicks(20);
            double relocated = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
            assertTrue(Math.abs(relocated - (AIRBORNE_FEET_Y - 4)) < 1.0E-4,
                () -> "A deliberate downward teleport was pulled back to the old surf plane: " + relocated);
            assertClientBlock(context, new BlockPos(2, AIRBORNE_FEET_Y - 5, 0), Blocks.BLUE_ICE);
        }));
    }

    @TestCase
    private static void testManualGhostsAndOldSurfTrailSurviveSectionAndChunkReplacement(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            BlockPos manual = new BlockPos(-2, AIRBORNE_FEET_Y + 2, 0);
            BlockPos fillFirst = manual.east();
            BlockPos fillSecond = fillFirst.east();
            runClientCommand(context, "cghostblock set -2 82 0 minecraft:gold_block");
            runClientCommand(context, "cghostblock fill -1 82 0 0 82 0 minecraft:blue_ice");
            teleport(singleplayerContext, new Vec3(2.5, AIRBORNE_FEET_Y, 0.5));
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.waitTicks(3);
            assertClientBlock(context, new BlockPos(2, AIRBORNE_FEET_Y - 1, 0), Blocks.BLUE_ICE);

            sendBiomeCorrections(singleplayerContext, manual, fillSecond);
            sendBlockCorrections(singleplayerContext, manual, fillFirst, fillSecond, AIRBORNE_SUPPORT);
            sendSectionCorrections(singleplayerContext, manual, fillFirst, fillSecond, AIRBORNE_SUPPORT);
            sendChunkCorrections(singleplayerContext, manual, fillSecond);
            context.waitTicks(3);
            assertClientBlock(context, manual, Blocks.GOLD_BLOCK);
            assertClientBlock(context, fillFirst, Blocks.BLUE_ICE);
            assertClientBlock(context, fillSecond, Blocks.BLUE_ICE);
            assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.BLUE_ICE);

            // Different authoritative states update the undo target while the requested overlay remains visible.
            setBlock(singleplayerContext, manual, Blocks.STONE);
            setBlock(singleplayerContext, fillFirst, Blocks.STONE);
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            assertClientBlock(context, manual, Blocks.GOLD_BLOCK);
            assertClientBlock(context, fillFirst, Blocks.BLUE_ICE);
            assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.BLUE_ICE);
            context.runOnClient(client -> {
                rightClickBlock(client, manual);
                rightClickBlock(client, fillFirst);
                rightClickBlock(client, fillSecond);
                rightClickBlock(client, AIRBORNE_SUPPORT);
            });
            assertClientBlock(context, manual, Blocks.STONE);
            assertClientBlock(context, fillFirst, Blocks.STONE);
            assertClientBlock(context, fillSecond, Blocks.AIR);
            assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.STONE);

            // A persistent old overlay must not return through the player when a refreshed chunk arrives after a teleport.
            BlockPos head = AIRBORNE_SUPPORT.above(2);
            runClientCommand(context, "cghostblock set 0 81 0 minecraft:gold_block");
            runClientCommand(context, "cghostblock surf 1 minecraft:blue_ice");
            teleport(singleplayerContext, new Vec3(0.5, AIRBORNE_FEET_Y, 0.5));
            sendChunkCorrections(singleplayerContext, head);
            context.waitTicks(5);
            assertAirborneSurfStable(context);
            assertClientBlock(context, head, Blocks.AIR);
            teleport(singleplayerContext, new Vec3(2.5, AIRBORNE_FEET_Y, 0.5));
            sendBlockCorrections(singleplayerContext, head);
            assertClientBlock(context, head, Blocks.GOLD_BLOCK);
            context.runOnClient(client -> rightClickBlock(client, head));
            assertClientBlock(context, head, Blocks.AIR);
        }));
    }

    @TestCase
    private static void testLiveServerBoatDrivesAndTurnsAcrossGhostIceWithoutDescending(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            Boat serverBoat = summon(singleplayerContext, EntityTypes.OAK_BOAT, new Vec3(0.5, AIRBORNE_FEET_Y, 0.5));
            int boatId = serverBoat.getId();
            Set<ChunkPos> visited = new HashSet<>();
            visited.add(ChunkPos.ZERO);
            double[] motion = {AIRBORNE_FEET_Y, AIRBORNE_FEET_Y, 0, 0, 0};
            Vec3[] previousPosition = {new Vec3(0.5, AIRBORNE_FEET_Y, 0.5)};
            try {
                singleplayerContext.getServer().runOnServer(_ -> {
                    serverBoat.setNoGravity(true);
                    serverBoat.setPos(0.5, AIRBORNE_FEET_Y, 0.5);
                    serverBoat.setDeltaMovement(0, 0, 0);
                    var player = singleplayerContext.getConnection().getServerPlayer();
                    assertTrue(player.startRiding(serverBoat, true, true), () -> "Server player failed to mount the live boat");
                    serverBoat.positionRider(player);
                });
                singleplayerContext.getConnection().waitForClientboundPackets();
                context.waitFor(client -> client.player != null && client.player.getVehicle() != null && client.player.getVehicle().getId() == boatId, 60);
                // Only the spawn/mount handshake is gravity-free. The actual drive uses normal boat physics on both sides.
                singleplayerContext.getServer().runOnServer(_ -> serverBoat.setNoGravity(false));
                singleplayerContext.getConnection().waitForClientboundPackets();
                context.runOnClient(client -> {
                    var player = Objects.requireNonNull(client.player);
                    var boat = (Boat) Objects.requireNonNull(Objects.requireNonNull(client.level).getEntity(boatId));
                    boat.setNoGravity(false);
                    boat.setPos(0.5, AIRBORNE_FEET_Y, 0.5);
                    boat.setDeltaMovement(0, 0, 0);
                    boat.setYRot(0);
                    player.setYRot(0);
                    boat.positionRider(player);
                    assertTrue(boat.isLocalInstanceAuthoritative() && boat.getControllingPassenger() == player,
                        () -> "The live boat is not locally controlled by the player");
                    assertTrue(!boat.isNoGravity(), () -> "The drive fixture disabled boat gravity");
                    tickSurfStart(client);
                    tickSurf(client);
                });
                singleplayerContext.getConnection().waitForServerboundPackets();
                context.getInput().holdKey(options -> options.keyUp);
                for (int step = 0; step < 80; step++) {
                    if (step == 30) {
                        context.getInput().holdKey(options -> options.keyRight);
                    } else if (step == 45) {
                        context.getInput().releaseKey(options -> options.keyRight);
                    }
                    context.waitTick();
                    int observedStep = step;
                    context.runOnClient(client -> {
                        var player = Objects.requireNonNull(client.player);
                        var boat = (Boat) Objects.requireNonNull(Objects.requireNonNull(client.level).getEntity(boatId));
                        assertTrue(player.getRootVehicle() == boat, () -> "The live boat fixture lost its mounted player");
                        double hullY = boat.getBoundingBox().minY;
                        motion[0] = Math.min(motion[0], hullY);
                        motion[1] = Math.max(motion[1], hullY);
                        Vec3 position = boat.position();
                        motion[2] += Math.hypot(position.x - previousPosition[0].x, position.z - previousPosition[0].z);
                        previousPosition[0] = position;
                        Vec3 velocity = boat.getDeltaMovement();
                        motion[3] = Math.max(motion[3], Math.hypot(velocity.x, velocity.z));
                        motion[4] = Math.max(motion[4], Math.abs(Math.IEEEremainder(boat.getYRot(), 360)));
                        visited.add(ChunkPos.containing(boat.blockPosition()));
                        assertTrue(Math.abs(hullY - AIRBORNE_FEET_Y) < 1.0E-4,
                            () -> "Driven boat lost its support plane at tick " + observedStep + ": hull=" + hullY + ", position=" + position + ", velocity=" + velocity);
                        assertBoatHasIceSupport(client, boat);
                        assertGhostClearsRiders(client, boat, Blocks.BLUE_ICE);
                    });
                }
                assertTrue(motion[2] > 16, () -> "Boat drive did not traverse multiple support cells: distance=" + motion[2]);
                assertTrue(motion[3] > 0.4, () -> "Boat drive never reached meaningful ice speed: " + motion[3]);
                assertTrue(motion[4] > 10, () -> "Boat steering input did not produce a meaningful turn: " + motion[4]);
                context.getInput().releaseKey(options -> options.keyUp);
                context.getInput().releaseKey(options -> options.keyRight);
                context.waitTicks(20);
                context.runOnClient(client -> {
                    var boat = (Boat) Objects.requireNonNull(Objects.requireNonNull(client.level).getEntity(boatId));
                    assertTrue(Math.abs(boat.getBoundingBox().minY - AIRBORNE_FEET_Y) < 1.0E-4,
                        () -> "Boat lost support while coasting after its driven turn");
                });
            } finally {
                context.getInput().releaseKey(options -> options.keyUp);
                context.getInput().releaseKey(options -> options.keyRight);
                singleplayerContext.getServer().runOnServer(_ -> {
                    var player = singleplayerContext.getConnection().getServerPlayer();
                    player.stopRiding();
                    serverBoat.discard();
                    teleport(player.level(), player, Vec3.atBottomCenterOf(SPAWN_POS), 0, 0);
                });
                singleplayerContext.getConnection().waitForClientboundPackets();
                context.runOnClient(client -> {
                    Objects.requireNonNull(client.player).stopRiding();
                    // The drive can leave trails beyond the small airborne fixture; end their session before restoring visited chunks.
                    ClientLevelEvents.UNLOAD_LEVEL.invoker().onUnloadLevel(false);
                });
                sendChunkCorrections(singleplayerContext, visited.stream().map(chunk -> chunk.getMiddleBlockPosition(AIRBORNE_FEET_Y)).toArray(BlockPos[]::new));
            }
        }));
    }

    @TestCase
    private static void testRapidFixedHeightDescentAbortKeepsLastSuccessfulRow(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withSurfAtHeight(context, singleplayerContext, 65, () -> {
            BlockPos initialSupport = new BlockPos(0, 64, 0);
            BlockPos firstCatch = initialSupport.below();
            setBlock(singleplayerContext, firstCatch, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                var level = Objects.requireNonNull(client.level);
                player.setPos(0.5, 65, 0.5);
                player.setDeltaMovement(0, 0, 0);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice 64");
                tickSurfStart(client);
                tickSurf(client);
                rightClickBlock(client, initialSupport);
                assertTrue(level.getBlockState(firstCatch).is(Blocks.BLUE_ICE), () -> "First fixed-Y click did not overlay its stone catch floor");
                assertTrue(Math.abs(player.getBoundingBox().minY - 65) < 1.0E-7, () -> "Rapid-click fixture already completed its first descent");

                // Click the catch floor before physics completes the first descent. Real stone must abort only this second step.
                rightClickBlock(client, firstCatch);
                assertTrue(level.getBlockState(firstCatch).is(Blocks.STONE), () -> "Second rapid click did not restore the catch floor's real stone");
            });
            context.waitTicks(20);
            double feet = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
            assertTrue(Math.abs(feet - 64) < 1.0E-5, () -> "Rapid descent abort did not retain the first successful landing height: " + feet);

            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                var level = Objects.requireNonNull(client.level);
                // A later jump releases deletion masks, making the retained fixed-Y observable without private state inspection.
                player.setPos(0.5, 65.05, 0.5);
                player.setDeltaMovement(0, 0.1, 0);
                player.setOnGround(false);
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(level.getBlockState(firstCatch).is(Blocks.BLUE_ICE), () -> "Aborting the second descent did not retain fixed-Y 63");
                assertTrue(level.getBlockState(initialSupport).isAir(), () -> "Aborting the second descent incorrectly reverted fixed-Y to the original row 64");
                assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
            });
            context.waitTicks(20);
            assertDescendedSurfStable(context, 64);
        }));
    }

    @TestCase
    private static void testSurfUndoOverRealStoneDoesNotForceDescent(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.runOnClient(client -> {
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE), () -> "Surf did not overlay the real stone fixture");
                rightClickBlock(client, AIRBORNE_SUPPORT);
                assertTrue(client.level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.STONE), () -> "Undo did not restore the real supporting stone");
            });
            context.waitTicks(20);
            double standingFeet = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
            assertTrue(Math.abs(standingFeet - AIRBORNE_FEET_Y) < 1.0E-5, () -> "Restored real stone did not retain its support height");
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                player.setPos(0.5, AIRBORNE_FEET_Y + 1.05, 0.5);
                player.setDeltaMovement(0, 0.1, 0);
                player.setOnGround(false);
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT.above()).is(Blocks.BLUE_ICE),
                    () -> "A blocked descent left surf pinned below a later upward jump");
                assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
            });
            assertEquals(Blocks.STONE.defaultBlockState(), singleplayerContext.getServer().computeOnServer(_ ->
                singleplayerContext.getConnection().getServerLevel().getBlockState(AIRBORNE_SUPPORT)),
                () -> "Undo modified the original real supporting stone");
        }));
    }

    @TestCase
    private static void testCircleUndoBelowHigherPlayerStaysRemovedWhileIdle(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            BlockPos lowerSurface = AIRBORNE_SUPPORT.below(2);
            setBlock(singleplayerContext, lowerSurface, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            runClientCommand(context, "cghostblock stop");
            runClientCommand(context, "cghostblock circle 5 minecraft:gold_block");
            context.runOnClient(client -> {
                tickSurf(client);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(lowerSurface).is(Blocks.GOLD_BLOCK), () -> "Circle fixture was not placed below the higher player");
                rightClickBlock(client, lowerSurface);
                tickSurf(client);
                assertTrue(client.level.getBlockState(lowerSurface).is(Blocks.STONE), () -> "A circle ghost immediately reappeared because the player was already above it");
            });
            context.waitTicks(20);
            assertClientBlock(context, lowerSurface, Blocks.STONE);
        }));
    }

    @TestCase
    private static void testMissHitDoesNotUndoOwnedAirOrConsumeInput(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            BlockPos invisibleGhost = new BlockPos(2, AIRBORNE_FEET_Y + 1, 0);
            BlockPos visibleGhost = new BlockPos(-2, AIRBORNE_FEET_Y + 1, 0);
            setBlock(singleplayerContext, invisibleGhost, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                var level = Objects.requireNonNull(client.level);
                player.connection.sendCommand("cghostblock set 2 81 0 minecraft:air");
                player.connection.sendCommand("cghostblock set -2 81 0 minecraft:gold_block");
                client.options.keyUse.setDown(true);
                try {
                    dispatchRightClick(client, BlockHitResult.miss(Vec3.atCenterOf(invisibleGhost), Direction.UP, invisibleGhost));
                    assertTrue(level.getBlockState(invisibleGhost).isAir(), () -> "A MISS ray endpoint restored an invisible owned AIR block");
                    dispatchRightClickBlock(client, visibleGhost);
                    assertTrue(level.getBlockState(visibleGhost).isAir(), () -> "A MISS ray endpoint consumed the input before a real ghost hit");
                } finally {
                    client.options.keyUse.setDown(false);
                    tickSurfStart(client);
                }
            });
        }));
    }

    @TestCase
    private static void testSurfFixedHeightRightClickDescendsAndKeepsNewRow(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            runClientCommand(context, "cghostblock surf 1 minecraft:blue_ice " + AIRBORNE_SUPPORT.getY());
            context.runOnClient(client -> {
                tickSurfStart(client);
                rightClickBlock(client, AIRBORNE_SUPPORT);
            });
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 1);
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                player.setPos(0.5, AIRBORNE_FEET_Y + 0.05, 0.5);
                player.setDeltaMovement(0, 0.1, 0);
                player.setOnGround(false);
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT).isAir(), () -> "Fixed-Y surf resumed its previous row after descending");
                assertTrue(client.level.getBlockState(AIRBORNE_SUPPORT.below()).is(Blocks.BLUE_ICE), () -> "Fixed-Y surf lost its decremented row");
            });
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 1);
            context.runOnClient(client -> rightClickBlock(client, AIRBORNE_SUPPORT.below()));
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 2);
        }));
    }

    @TestCase
    private static void testSurfBoatDescentKeepsCatchFloorAndClearsRiders(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            var originalPosition = player.position();
            var boat = Objects.requireNonNull(EntityTypes.OAK_BOAT.create(level, EntitySpawnReason.COMMAND));
            var secondRider = Objects.requireNonNull(EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND));
            boat.setId(2_000_000_003);
            secondRider.setId(2_000_000_004);
            try {
                boat.setPos(0.5, AIRBORNE_FEET_Y, 0.5);
                assertTrue(player.startRiding(boat, true, true), () -> "Player failed to mount the descending boat fixture");
                assertTrue(secondRider.startRiding(boat, true, true), () -> "Second rider failed to mount the descending boat fixture");
                boat.positionRider(player);
                boat.positionRider(secondRider);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE), () -> "Boat fixture has no pre-click support: boat="
                    + boat.getBoundingBox() + ", player=" + player.getBoundingBox() + ", second rider=" + secondRider.getBoundingBox());
                rightClickBlock(client, AIRBORNE_SUPPORT);
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT).isAir(), () -> "Boat descent did not clear the old platform");
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below()).is(Blocks.BLUE_ICE), () -> "Boat descent did not create its catch floor: boat="
                    + boat.getBoundingBox() + ", player=" + player.getBoundingBox() + ", second rider=" + secondRider.getBoundingBox());

                boat.setPos(0.5, AIRBORNE_FEET_Y - 1, 0.5);
                boat.setDeltaMovement(0, 0, 0);
                boat.positionRider(player);
                boat.positionRider(secondRider);
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below()).is(Blocks.BLUE_ICE), () -> "Completed boat descent deleted its own catch floor");
                assertGhostClearsRiders(client, boat, Blocks.BLUE_ICE);

                boat.setPos(0.5, AIRBORNE_FEET_Y + 0.05, 0.5);
                boat.setDeltaMovement(0, 0.1, 0);
                boat.setOnGround(false);
                boat.positionRider(player);
                boat.positionRider(secondRider);
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE), () -> "Boat descent prevented later upward height following");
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
    private static void testSurfHeldRightClickConsumesOnlyOneStep(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            context.runOnClient(client -> {
                var level = Objects.requireNonNull(client.level);
                client.options.keyUse.setDown(true);
                try {
                    dispatchRightClickBlock(client, AIRBORNE_SUPPORT);
                    tickSurfStart(client);
                    tickSurf(client);
                    assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below()).is(Blocks.BLUE_ICE), () -> "First held click did not produce its lower support");
                    dispatchRightClickBlock(client, AIRBORNE_SUPPORT.below());
                    tickSurfStart(client);
                    tickSurf(client);
                    assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below()).is(Blocks.BLUE_ICE), () -> "Holding right-click consumed a second descending step");
                    assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below(2)).isAir(), () -> "Holding right-click created another lower row");
                } finally {
                    client.options.keyUse.setDown(false);
                    tickSurfStart(client);
                }
                rightClickBlock(client, AIRBORNE_SUPPORT.below());
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below()).isAir(), () -> "Releasing and pressing right-click did not allow a new step");
                assertTrue(level.getBlockState(AIRBORNE_SUPPORT.below(2)).is(Blocks.BLUE_ICE), () -> "Fresh click did not create the second descending support");
            });
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 2);
        }));
    }

    @TestCase
    private static void testManualGhostRightClickRestoresOriginalWithoutActiveSurf(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            // Keep a real floor while testing the input latch with no repeating ghost mode active.
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.STONE);
            BlockPos originalStone = new BlockPos(2, AIRBORNE_FEET_Y + 1, 0);
            setBlock(singleplayerContext, originalStone, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            runClientCommand(context, "cghostblock stop");
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                var level = Objects.requireNonNull(client.level);
                player.connection.sendCommand("cghostblock set 2 81 0 minecraft:blue_ice");
                assertTrue(level.getBlockState(originalStone).is(Blocks.BLUE_ICE), () -> "Manual ghost fixture was not placed");
                rightClickBlock(client, originalStone);
                assertTrue(level.getBlockState(originalStone).is(Blocks.STONE), () -> "Manual ghost undo did not restore the original stone");

                BlockPos first = new BlockPos(-2, AIRBORNE_FEET_Y + 2, 0);
                BlockPos second = first.east();
                player.connection.sendCommand("cghostblock fill -2 82 0 -1 82 0 minecraft:gold_block");
                rightClickBlock(client, first);
                assertTrue(level.getBlockState(first).isAir(), () -> "Filled ghost block did not undo to air");
                assertTrue(level.getBlockState(second).is(Blocks.GOLD_BLOCK), () -> "Undo removed another filled ghost block");
                rightClickBlock(client, second);
                assertTrue(level.getBlockState(second).isAir(), () -> "Input release did not reset the latch while no repeating mode was active");
            });
            assertEquals(Blocks.STONE.defaultBlockState(), singleplayerContext.getServer().computeOnServer(_ ->
                singleplayerContext.getConnection().getServerLevel().getBlockState(originalStone)),
                () -> "Ghost undo modified the real server stone");
        }));
    }

    @TestCase
    private static void testAuthoritativeSameStateUpdateRemovesGhostUndoOwnership(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            BlockPos target = new BlockPos(2, AIRBORNE_FEET_Y + 2, 0);
            runClientCommand(context, "cghostblock set 2 82 0 minecraft:blue_ice");
            assertClientBlock(context, target, Blocks.BLUE_ICE);
            // Server AIR -> BLUE_ICE arrives while the client already displays the identical ghost state.
            setBlock(singleplayerContext, target, Blocks.BLUE_ICE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.runOnClient(client -> rightClickBlock(client, target));
            assertClientBlock(context, target, Blocks.BLUE_ICE);
            assertEquals(Blocks.BLUE_ICE.defaultBlockState(), singleplayerContext.getServer().computeOnServer(_ ->
                singleplayerContext.getConnection().getServerLevel().getBlockState(target)),
                () -> "Right-click modified an authoritative real blue-ice block");
        }));
    }

    @TestCase
    private static void testSurfCanJumpBackAboveARightClickDescent(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            context.runOnClient(client -> rightClickBlock(client, AIRBORNE_SUPPORT));
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 1);
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                player.setPos(0.5, AIRBORNE_FEET_Y + 0.05, 0.5);
                player.setDeltaMovement(0, 0.1, 0);
                player.setOnGround(false);
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE),
                    () -> "A completed descent permanently suppressed a row needed by a later upward jump");
                assertGhostClearsRiders(client, player, Blocks.BLUE_ICE);
            });
            context.waitTicks(20);
            assertAirborneSurfStable(context);
        }));
    }

    @TestCase
    private static void testSurfRightClickDescendsTwoLevels(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            context.runOnClient(client -> {
                rightClickBlock(client, AIRBORNE_SUPPORT);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT).isAir(), () -> "Right-click did not remove the owned ghost support");
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(client.level.getBlockState(AIRBORNE_SUPPORT).isAir(), () -> "Surf immediately refilled the clicked support");
                assertTrue(client.level.getBlockState(AIRBORNE_SUPPORT.below()).is(Blocks.BLUE_ICE), () -> "Surf did not create the next lower platform before physics");
            });

            // A real update to the old row must not reactivate the removed ghost cell.
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.STONE);
            singleplayerContext.getConnection().waitForClientboundPackets();
            setBlock(singleplayerContext, AIRBORNE_SUPPORT, Blocks.AIR);
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 1);
            assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.AIR);

            context.runOnClient(client -> {
                rightClickBlock(client, AIRBORNE_SUPPORT.below());
                tickSurfStart(client);
                tickSurf(client);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(AIRBORNE_SUPPORT.below()).isAir(), () -> "Second right-click support was refilled");
                assertTrue(client.level.getBlockState(AIRBORNE_SUPPORT.below(2)).is(Blocks.BLUE_ICE), () -> "Second right-click did not make a further descending step");
            });
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 2);
            assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.AIR);
            assertClientBlock(context, AIRBORNE_SUPPORT.below(), Blocks.AIR);
        }));
    }

    @TestCase
    private static void testSurfRightClickClearsWideCornerForDescent(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                player.setPos(1.0, AIRBORNE_FEET_Y, 1.0);
                player.setDeltaMovement(0, 0, 0);
                player.connection.sendCommand("cghostblock surf 3 minecraft:blue_ice");
                tickSurfStart(client);
                tickSurf(client);
                rightClickBlock(client, AIRBORNE_SUPPORT);
                tickSurfStart(client);
                tickSurf(client);
                var descentCorridor = player.getBoundingBox().move(0, -1, 0).deflate(1.0E-7);
                var level = Objects.requireNonNull(client.level);
                for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-1, AIRBORNE_FEET_Y - 1, -1), new BlockPos(2, AIRBORNE_FEET_Y - 1, 2))) {
                    if (!level.getBlockState(pos).is(Blocks.BLUE_ICE)) {
                        continue;
                    }
                    for (var box : level.getBlockState(pos).getCollisionShape(level, pos).toAabbs()) {
                        assertTrue(!box.move(pos).intersects(descentCorridor), () -> "An adjacent ghost block still blocks descent at a wide-platform corner");
                    }
                }
            });
            context.waitTicks(20);
            assertDescendedSurfStable(context, AIRBORNE_FEET_Y - 1);
            assertClientBlock(context, AIRBORNE_SUPPORT, Blocks.AIR);
        }));
    }

    @TestCase
    private static void testSurfRightClickPreservesRealBlockInteraction(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> {
            BlockPos realBase = AIRBORNE_SUPPORT.east(2);
            BlockPos lever = realBase.above();
            setBlock(singleplayerContext, realBase, Blocks.STONE);
            setBlock(singleplayerContext, lever, Blocks.LEVER.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR));
            singleplayerContext.getConnection().waitForClientboundPackets();
            context.runOnClient(client -> {
                rightClickBlock(client, realBase);
                assertTrue(Objects.requireNonNull(client.level).getBlockState(realBase).is(Blocks.STONE), () -> "Right-click deleted an unowned real block");
                rightClickBlock(client, lever);
            });
            singleplayerContext.getConnection().waitForServerboundPackets();
            boolean powered = singleplayerContext.getServer().computeOnServer(_ -> {
                BlockState state = singleplayerContext.getConnection().getServerLevel().getBlockState(lever);
                return state.is(Blocks.LEVER) && state.getValue(BlockStateProperties.POWERED);
            });
            assertTrue(powered, () -> "Normal right-click interaction did not reach the real lever on the server");
            assertClientBlock(context, realBase, Blocks.STONE);
            assertAirborneSurfStable(context);
        }));
    }

    @TestCase
    private static void testSurfRightClickSuppressionClearsOnRestartAndWorldUnload(ClientGameTestContext context, TestSingleplayerContext singleplayerContext) {
        runTest(context, singleplayerContext, () -> withAirborneSurf(context, singleplayerContext, () -> context.runOnClient(client -> {
            var player = Objects.requireNonNull(client.player);
            var level = Objects.requireNonNull(client.level);
            rightClickBlock(client, AIRBORNE_SUPPORT);
            tickSurfStart(client);
            assertTrue(level.getBlockState(AIRBORNE_SUPPORT).isAir(), () -> "Right-click did not establish a removed cell");
            player.connection.sendCommand("cghostblock stop");
            player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
            tickSurfStart(client);
            assertTrue(level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE), () -> "Stopped surf retained a deleted-cell suppression on restart");

            rightClickBlock(client, AIRBORNE_SUPPORT);
            tickSurfStart(client);
            assertTrue(level.getBlockState(AIRBORNE_SUPPORT).isAir(), () -> "Second right-click did not establish a removed cell");
            // This is the same production lifecycle callback used during an actual dimension change.
            ClientLevelEvents.UNLOAD_LEVEL.invoker().onUnloadLevel(false);
            player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
            tickSurfStart(client);
            assertTrue(level.getBlockState(AIRBORNE_SUPPORT).is(Blocks.BLUE_ICE), () -> "World unload retained a deleted-cell suppression");
        })));
    }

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

    private static void rightClickBlock(Minecraft client, BlockPos pos) {
        rightClick(client, new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false));
    }

    private static void rightClick(Minecraft client, HitResult hit) {
        client.options.keyUse.setDown(true);
        try {
            dispatchRightClick(client, hit);
        } finally {
            client.options.keyUse.setDown(false);
            // A fresh click requires the same release/reset that the production START callback observes.
            tickSurfStart(client);
        }
    }

    private static void dispatchRightClickBlock(Minecraft client, BlockPos pos) {
        dispatchRightClick(client, new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false));
    }

    private static void dispatchRightClick(Minecraft client, HitResult hit) {
        var previousHit = client.hitResult;
        client.hitResult = hit;
        try {
            // Exercise the real input dispatch, including the ghost interception and normal vanilla fallback.
            var method = Minecraft.class.getDeclaredMethod("startUseItem");
            method.setAccessible(true);
            method.invoke(client);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Cannot dispatch a right-click through Minecraft", e);
        } finally {
            client.hitResult = previousHit;
        }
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
                    var body = rider.getBoundingBox();
                    // Normal boat seats place the rider's feet below the hull. The hull is the physical support plane.
                    double guardedMinY = rider == root ? body.minY : Math.min(body.maxY, Math.max(body.minY, root.getBoundingBox().minY));
                    if (guardedMinY >= body.maxY - 1.0E-7) {
                        continue;
                    }
                    var guardedBody = new AABB(body.minX, guardedMinY, body.minZ, body.maxX, body.maxY, body.maxZ).deflate(1.0E-7);
                    assertTrue(!collision.intersects(guardedBody),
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

    private static void assertDescendedSurfStable(ClientGameTestContext context, int feetY) {
        double actualFeet = context.computeOnClient(client -> Objects.requireNonNull(client.player).getBoundingBox().minY);
        assertTrue(Math.abs(actualFeet - feetY) < 1.0E-5, () -> "Right-click descent did not settle at " + feetY + ": " + actualFeet);
        assertClientBlock(context, new BlockPos(0, feetY - 1, 0), Blocks.BLUE_ICE);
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

    private static void sendBlockCorrections(TestSingleplayerContext singleplayerContext, BlockPos... positions) {
        singleplayerContext.getServer().runOnServer(_ -> {
            var level = singleplayerContext.getConnection().getServerLevel();
            var player = singleplayerContext.getConnection().getServerPlayer();
            for (BlockPos pos : positions) {
                player.connection.send(new ClientboundBlockUpdatePacket(level, pos));
            }
        });
        singleplayerContext.getConnection().waitForClientboundPackets();
    }

    private static void assertBoatHasIceSupport(Minecraft client, Boat boat) {
        var bounds = boat.getBoundingBox();
        var level = Objects.requireNonNull(client.level);
        boolean supported = false;
        for (int x = (int) Math.floor(bounds.minX); x <= (int) Math.floor(bounds.maxX); x++) {
            for (int z = (int) Math.floor(bounds.minZ); z <= (int) Math.floor(bounds.maxZ); z++) {
                if (x + 1 > bounds.minX + 1.0E-7 && x < bounds.maxX - 1.0E-7
                    && z + 1 > bounds.minZ + 1.0E-7 && z < bounds.maxZ - 1.0E-7) {
                    BlockPos support = new BlockPos(x, AIRBORNE_FEET_Y - 1, z);
                    assertTrue(level.getBlockState(support).is(Blocks.BLUE_ICE), () -> "Mixed terrain beneath the boat hull at " + support);
                    supported = true;
                }
            }
        }
        assertTrue(supported, () -> "The live boat has no ghost ice beneath its physical hull");
    }

    private static void sendBiomeCorrections(TestSingleplayerContext singleplayerContext, BlockPos... positions) {
        singleplayerContext.getServer().runOnServer(_ -> {
            var level = singleplayerContext.getConnection().getServerLevel();
            Set<ChunkPos> chunks = new HashSet<>();
            for (BlockPos pos : positions) {
                chunks.add(ChunkPos.containing(pos));
            }
            var packet = ClientboundChunksBiomesPacket.forChunks(chunks.stream().map(chunk -> level.getChunk(chunk.x(), chunk.z())).toList());
            singleplayerContext.getConnection().getServerPlayer().connection.send(packet);
        });
        singleplayerContext.getConnection().waitForClientboundPackets();
    }

    private static void sendSectionCorrections(TestSingleplayerContext singleplayerContext, BlockPos... positions) {
        singleplayerContext.getServer().runOnServer(_ -> {
            var level = singleplayerContext.getConnection().getServerLevel();
            var player = singleplayerContext.getConnection().getServerPlayer();
            Map<SectionPos, ShortOpenHashSet> sections = new HashMap<>();
            for (BlockPos pos : positions) {
                sections.computeIfAbsent(SectionPos.of(pos), _ -> new ShortOpenHashSet()).add(SectionPos.sectionRelativePos(pos));
            }
            sections.forEach((section, changes) -> player.connection.send(new ClientboundSectionBlocksUpdatePacket(section, changes,
                level.getChunk(section.x(), section.z()).getSection(level.getSectionIndex(section.minBlockY())))));
        });
        singleplayerContext.getConnection().waitForClientboundPackets();
    }

    private static void sendChunkCorrections(TestSingleplayerContext singleplayerContext, BlockPos... positions) {
        singleplayerContext.getServer().runOnServer(_ -> {
            var level = singleplayerContext.getConnection().getServerLevel();
            var player = singleplayerContext.getConnection().getServerPlayer();
            Set<ChunkPos> chunks = new HashSet<>();
            for (BlockPos pos : positions) {
                chunks.add(ChunkPos.containing(pos));
            }
            for (ChunkPos chunk : chunks) {
                player.connection.send(new ClientboundLevelChunkWithLightPacket(level.getChunk(chunk.x(), chunk.z()), level.getLightEngine(), null, null));
            }
        });
        singleplayerContext.getConnection().waitForClientboundPackets();
    }

    private static void withAirborneSurf(ClientGameTestContext context, TestSingleplayerContext singleplayerContext, Runnable action) {
        withSurfAtHeight(context, singleplayerContext, AIRBORNE_FEET_Y, action);
    }

    private static void withSurfAtHeight(ClientGameTestContext context, TestSingleplayerContext singleplayerContext, int feetY, Runnable action) {
        Map<BlockPos, BlockState> original = singleplayerContext.getServer().computeOnServer(_ -> {
            Map<BlockPos, BlockState> states = new HashMap<>();
            for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-2, feetY - 8, -2), new BlockPos(2, feetY + 4, 2))) {
                states.put(pos.immutable(), singleplayerContext.getConnection().getServerLevel().getBlockState(pos));
            }
            return states;
        });
        teleport(singleplayerContext, new Vec3(0.5, feetY, 0.5));
        singleplayerContext.getConnection().waitForClientboundPackets();
        try {
            context.runOnClient(client -> {
                var player = Objects.requireNonNull(client.player);
                player.setPos(0.5, feetY, 0.5);
                player.setDeltaMovement(0, 0, 0);
                player.setOnGround(true);
                player.connection.sendCommand("cghostblock surf 1 minecraft:blue_ice");
                tickSurfStart(client);
                tickSurf(client);
            });
            assertDescendedSurfStable(context, feetY);
            action.run();
        } finally {
            runClientCommand(context, "cghostblock stop");
            // Persistent overlay intent belongs to a world session; each fixture restores a fresh session.
            context.runOnClient(_ -> ClientLevelEvents.UNLOAD_LEVEL.invoker().onUnloadLevel(false));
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
            context.runOnClient(_ -> ClientLevelEvents.UNLOAD_LEVEL.invoker().onUnloadLevel(false));
            context.runOnClient(client -> original.forEach((pos, state) -> Objects.requireNonNull(client.level).setBlock(pos, state, 18)));
        }
    }
}
