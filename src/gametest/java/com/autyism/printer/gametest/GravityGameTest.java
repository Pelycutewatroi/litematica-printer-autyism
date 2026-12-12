package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import com.autyism.printer.handler.ModuleManager;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.malilib.util.LayerMode;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.List;
import static com.autyism.printer.gametest.Fix18GameTest.*;

public final class GravityGameTest implements FabricClientGameTest {
    private static void start(ClientGameTestContext ctx) {
        ctx.runOnClient(c -> {
            GT.enablePrint();
            var range = DataManager.getRenderLayerRange();
            range.setAxis(Direction.Axis.Y);
            range.setLayerMode(LayerMode.LAYER_RANGE);
            range.setLayerRangeMax(67);
            range.setLayerRangeMin(65);
            range.setLayerRangeMax(67);
        });
    }

    private static void single(ClientGameTestContext ctx, TestSingleplayerContext sp,
                               BlockState base, BlockState want) {
        put(sp, TARGET, AIR);
        put(sp, TARGET.below(), base);
        ctx.runOnClient(c -> GT.setSchematic(TARGET, TARGET, p -> want));
        ctx.waitTicks(5);
        start(ctx);
        GT.waitServer(ctx, () -> get(sp, TARGET) == want, 100, "base=" + base + " want=" + want);
        ctx.waitTicks(6);
        ctx.runOnClient(c -> GT.disableAll());
        if (get(sp, TARGET) != want) throw new AssertionError("unstable " + want);
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!GTFilter.enabled("gravity")) return;
        try (var sp = GT.newWorld(ctx)) {
            setup(ctx, sp);
            sp.getServer().runCommand("gamemode creative @a");
            for (Block block : List.of(Blocks.ANVIL, Blocks.CHIPPED_ANVIL, Blocks.DAMAGED_ANVIL)) {
                for (Direction direction : Direction.Plane.HORIZONTAL)
                    single(ctx, sp, STONE, block.defaultBlockState().setValue(AnvilBlock.FACING, direction));
            }
            GT.log("[gravity] 12 anvil states OK");
            for (BlockState base : List.of(Blocks.OAK_SLAB.defaultBlockState(),
                    Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP),
                    Blocks.OAK_STAIRS.defaultBlockState(), Blocks.OAK_FENCE.defaultBlockState(),
                    Blocks.COBBLESTONE_WALL.defaultBlockState(), Blocks.CHEST.defaultBlockState(),
                    Blocks.GLASS.defaultBlockState())) {
                single(ctx, sp, base, Blocks.SAND.defaultBlockState());
            }
            int powders = 0;
            for (Block block : BuiltInRegistries.BLOCK) {
                if (block instanceof ConcretePowderBlock) {
                    single(ctx, sp, STONE, block.defaultBlockState());
                    powders++;
                }
            }
            if (powders != 16) throw new AssertionError("powders=" + powders);
            for (Block block : List.of(Blocks.RED_SAND, Blocks.GRAVEL, Blocks.DRAGON_EGG,
                    Blocks.SUSPICIOUS_SAND, Blocks.SUSPICIOUS_GRAVEL))
                single(ctx, sp, STONE, block.defaultBlockState());

            put(sp, TARGET, AIR);
            put(sp, TARGET.below(), AIR);
            put(sp, TARGET.east(), STONE);
            GT.setSchematicStable(ctx, TARGET, TARGET, p -> Blocks.GRAVEL.defaultBlockState());
            start(ctx);
            ctx.waitTicks(45);
            if (!get(sp, TARGET).isAir() || !get(sp, TARGET.below()).isAir())
                throw new AssertionError("placed without support");
            // Isolate the water source. Flowing water can break grass in the same arena.
            put(sp, TARGET.below(2), Blocks.DIRT.defaultBlockState());
            for (var side : Direction.Plane.HORIZONTAL) put(sp, TARGET.below().relative(side), STONE);
            for (var unsafe : List.of(Blocks.SHORT_GRASS, Blocks.WATER)) {
                put(sp, TARGET.below(), unsafe.defaultBlockState());
                ctx.waitFor(c -> c.level.getBlockState(TARGET.below()).is(unsafe), 60);
                ctx.waitTicks(15);
                var target = get(sp, TARGET);
                var below = get(sp, TARGET.below());
                GT.log("[gravity] unsafe=" + unsafe + " target=" + target + " below=" + below);
                if (!target.isAir() || !below.is(unsafe))
                    throw new AssertionError("unsupported on " + unsafe + " target=" + target + " below=" + below);
            }
            put(sp, TARGET.below(), STONE);
            for (var side : Direction.Plane.HORIZONTAL) put(sp, TARGET.below().relative(side), AIR);
            GT.waitServer(ctx, () -> get(sp, TARGET).is(Blocks.GRAVEL), 100, "support added");
            ctx.runOnClient(c -> GT.disableAll());
            put(sp, TARGET.east(), AIR);
            put(sp, TARGET, AIR);
            put(sp, TARGET.below(), AIR);
            List<BlockState> column = List.of(STONE, Blocks.SAND.defaultBlockState(),
                    Blocks.GRAVEL.defaultBlockState(), Blocks.RED_CONCRETE_POWDER.defaultBlockState());
            BlockPos low = TARGET.below(), high = TARGET.above(2);
            GT.setSchematicStable(ctx, low, high, p -> column.get(p.getY() - low.getY()));
            sp.getServer().runCommand("tp @a 200.5 66 200.5 -90 30");
            ctx.waitFor(c -> c.player.getY() >= 65.9, 100);
            ctx.runOnClient(c -> {
                c.player.getAbilities().flying = true;
                c.player.onUpdateAbilities();
                Configs.Print.LAYERED_MODE.setBooleanValue(false);
                Configs.Core.Y_REVERSE.setBooleanValue(true);
                GT.enablePrint();
            });
            GT.waitServer(ctx, () -> GT.mismatches(sp, low, high, p -> column.get(p.getY() - 64)).isEmpty(),
                    200, "reverse column");
            ctx.waitTicks(10);
            if (!GT.mismatches(sp, low, high, p -> column.get(p.getY() - 64)).isEmpty())
                throw new AssertionError("unstable column");
            ctx.runOnClient(c -> GT.disableAll());
            for (int h = 2; h >= 0; h--) put(sp, TARGET.above(h), AIR);
            sp.getServer().runCommand("gamemode survival @a");
            sp.getServer().runCommand("clear @a");
            GT.setSchematicStable(ctx, TARGET, TARGET, p -> Blocks.RED_SAND.defaultBlockState());
            ctx.runOnClient(c -> {
                c.options.keyShift.setDown(true);
                GT.enablePrint();
            });
            ctx.waitTicks(30);
            if (!get(sp, TARGET).isAir()) throw new AssertionError("missing material");
            sp.getServer().runOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                player.getInventory().setItem(14, new ItemStack(Items.RED_SAND, 2));
                player.inventoryMenu.sendAllDataToRemote();
            });
            GT.waitServer(ctx, () -> get(sp, TARGET).is(Blocks.RED_SAND), 200, "refill while sneaking");
            if (!ctx.computeOnClient(c -> c.player.isShiftKeyDown())) throw new AssertionError("lost shift");
            GT.log("[gravity] shapes, 16 powders, delayed support, column and refill OK");
        } finally {
            ctx.runOnClient(c -> {
                c.options.keyShift.setDown(false);
                GT.disableAll();
                Configs.Core.Y_REVERSE.setBooleanValue(false);
                DataManager.getRenderLayerRange().setLayerMode(LayerMode.ALL);
            });
            TestSchematicRegion.clear();
        }
    }
}
