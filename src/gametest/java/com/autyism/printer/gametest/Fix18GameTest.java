package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import com.autyism.printer.handler.ModuleManager;
import com.autyism.printer.printer.ActionManager;
import com.autyism.printer.printer.TickTrace;
import com.autyism.printer.utils.InventoryUtils;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.malilib.util.LayerMode;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public final class Fix18GameTest implements FabricClientGameTest {
    static final BlockPos TARGET = new BlockPos(202, 65, 200);
    static final BlockState AIR = Blocks.AIR.defaultBlockState();
    static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private final List<String> errors = new ArrayList<>();

    private void check(boolean ok, String label) {
        GT.log("[fix18] " + label + " " + (ok ? "OK" : "FAIL"));
        if (!ok) errors.add(label);
    }

    static void put(TestSingleplayerContext sp, BlockPos p, BlockState state) {
        sp.getServer().runOnServer(s -> s.overworld().setBlockAndUpdate(p, state));
    }

    static BlockState get(TestSingleplayerContext sp, BlockPos p) {
        return sp.getServer().computeOnServer(s -> s.overworld().getBlockState(p));
    }

    static void setup(ClientGameTestContext ctx, TestSingleplayerContext sp) {
        GT.randomTicksOff(sp);
        GT.clearArena(sp, 192, 192, 224, 210, 75);
        sp.getServer().runCommand("tp @a 200.5 64 200.5 -90 30");
        ctx.waitFor(c -> c.player != null && Math.abs(c.player.getX() - 200.5) < .01, 200);
        ctx.waitTicks(15);
        ctx.runOnClient(c -> {
            Configs.Core.WORK_RANGE.setDoubleValue(4);
            Configs.Core.ITERATION_TIME_LIMIT.setIntegerValue(2);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
        });
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!GTFilter.enabled("fix18")) return;
        try (TestSingleplayerContext sp = GT.newWorld(ctx)) {
            setup(ctx, sp);
            sp.getServer().runCommand("gamemode creative @a");
            BlockPos far = TARGET.offset(15, -1, 0);
            put(sp, TARGET.below(), STONE);
            GT.setSchematicStable(ctx, TARGET.below(), far.above(),
                    p -> p.equals(TARGET) || p.equals(far) ? STONE : AIR);
            ctx.runOnClient(c -> GT.enablePrint());
            ctx.waitTicks(90);
            GT.log("[fix18] ALL " + ctx.computeOnClient(c -> ModuleManager.PRINT.debugState()
                    + " far=" + ModuleManager.PRINT.getWaitingFarPos() + " stop=" + TickTrace.stop));
            check(get(sp, TARGET) == STONE && get(sp, far).isAir(), "ALL reachable above distant gap");
            check(ctx.computeOnClient(c -> ModuleManager.PRINT.getAnnouncements().stream()
                    .noneMatch(a -> a.stats().layer() == far.getY())), "no false completion");
            ctx.runOnClient(c -> GT.disableAll());
            put(sp, TARGET, AIR);
            // Switch modes during an active pass without resetting the printer via GT.enablePrint.
            var upper = TARGET.above();
            GT.setSchematicStable(ctx, TARGET, upper, p -> STONE);
            ctx.runOnClient(c -> {
                Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
                GT.enablePrint();
                var range = DataManager.getRenderLayerRange();
                range.setAxis(Direction.Axis.Y);
                range.setLayerMode(LayerMode.SINGLE_LAYER);
                range.setLayerSingle(65);
            });
            ctx.waitTicks(30);
            check(get(sp, TARGET) == STONE && get(sp, upper).isAir(), "single respects Y");
            ctx.runOnClient(c -> {
                var range = DataManager.getRenderLayerRange();
                range.setLayerMode(LayerMode.LAYER_RANGE);
                range.setLayerRangeMax(66);
                range.setLayerRangeMin(66);
                range.setLayerRangeMax(66);
            });
            put(sp, TARGET, AIR);
            ctx.waitTicks(30);
            check(get(sp, upper) == STONE && get(sp, TARGET).isAir(), "range after single");
            ctx.runOnClient(c -> DataManager.getRenderLayerRange().setLayerMode(LayerMode.ALL));
            ctx.waitTicks(60);
            check(get(sp, TARGET) == STONE, "revisit in ALL");
            ctx.runOnClient(c -> {
                GT.disableAll();
                Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
            });
            put(sp, upper, AIR);
            put(sp, TARGET, AIR);
            BlockState anvil = Blocks.ANVIL.defaultBlockState().setValue(AnvilBlock.FACING, Direction.SOUTH);
            GT.setSchematicStable(ctx, TARGET.below(), TARGET,
                    p -> p.equals(TARGET) ? anvil : Blocks.DIRT.defaultBlockState());
            ctx.runOnClient(c -> {
                GT.enablePrint();
                var range = DataManager.getRenderLayerRange();
                range.setAxis(Direction.Axis.Y);
                range.setLayerMode(LayerMode.SINGLE_LAYER);
                range.setLayerSingle(TARGET.getY());
            });
            ctx.waitTicks(70);
            check(get(sp, TARGET) == anvil && get(sp, TARGET.below()) == STONE, "anvil on real support");
            ctx.runOnClient(c -> {
                GT.disableAll();
                DataManager.getRenderLayerRange().setLayerMode(LayerMode.ALL);
            });
            put(sp, TARGET, AIR);
            sp.getServer().runCommand("gamemode survival @a");
            sp.getServer().runOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                player.getInventory().clearContent();
                player.getInventory().setSelectedSlot(0);
                player.getInventory().setItem(0, new ItemStack(Items.DIRT, 8));
                player.getInventory().setItem(10, new ItemStack(Items.STONE, 8));
                player.inventoryMenu.sendAllDataToRemote();
            });
            ctx.runOnClient(c -> {
                c.options.keyShift.setDown(true);
                c.player.getInventory().setSelectedSlot(0);
            });
            ctx.waitTicks(12);
            ctx.runOnClient(c -> {
                if (!c.player.isShiftKeyDown() || !InventoryUtils.swapIntoHotbar(c.player, 10, 1))
                    throw new AssertionError("setup shift/swap");
                check(InventoryUtils.switchToItemsResult(c.player, new Item[]{Items.STONE})
                        == InventoryUtils.ItemSwitchResult.WAITING, "non-selected SWAP must settle");
            });
            ctx.waitTicks(12);
            ctx.runOnClient(c -> {
                var inv = c.player.getInventory();
                inv.setSelectedSlot(1);
                if (!c.player.getMainHandItem().is(Items.STONE)) throw new AssertionError("setup stone");
                var manager = ActionManager.INSTANCE;
                manager.queueClick(TARGET.below(), Direction.UP, Vec3.ZERO, true, TARGET);
                inv.setSelectedSlot(0);
                int sent = manager.sentCount;
                manager.sendQueue(c.player);
                check(manager.sentCount == sent && manager.target == null, "cancel stale hand");
            });
            ctx.waitTicks(10);
            check(get(sp, TARGET).isAir(), "no wrong block on server");
            if (!errors.isEmpty()) throw new AssertionError(errors.toString());
        } finally {
            ctx.runOnClient(c -> {
                c.options.keyShift.setDown(false);
                GT.disableAll();
                DataManager.getRenderLayerRange().setLayerMode(LayerMode.ALL);
            });
            TestSchematicRegion.clear();
        }
    }
}
