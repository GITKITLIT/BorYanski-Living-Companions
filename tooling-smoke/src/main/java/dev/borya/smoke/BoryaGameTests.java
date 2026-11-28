package dev.borya.smoke;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;

public final class BoryaGameTests implements FabricGameTest {
    @GameTest(templateName = FabricGameTest.EMPTY_STRUCTURE)
    public void canChangeAndObserveTestWorld(TestContext context) {
        BlockPos position = new BlockPos(1, 1, 1);
        context.setBlockState(position, Blocks.GOLD_BLOCK);
        context.expectBlock(Blocks.GOLD_BLOCK, position);
        context.complete();
    }
}
