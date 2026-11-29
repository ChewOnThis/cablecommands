package net.earthcomputer.clientcommands.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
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
