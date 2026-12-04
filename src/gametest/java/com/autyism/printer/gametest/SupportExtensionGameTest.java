package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 玩家场景：世界里已有一块 4x4 石头底座（投影里也有），投影要把它向 +X/+Z 扩成 8x8，并在上面再铺一层。
 * 扩出去的格子在扫描当时没有可贴的面，必须等邻居被服务端确认后回来放；结果不能依赖扫描顺序和分层开关。
 */
@SuppressWarnings("UnstableApiUsage")
public final class SupportExtensionGameTest implements FabricClientGameTest {
    private static final BlockPos MIN = new BlockPos(900, 65, 700);
    private static final BlockPos MAX = new BlockPos(907, 66, 707);
    private static final int BASE_MAX_X = 903;
    private static final int BASE_MAX_Z = 703;
    private static final int TICKS = 2000;

    /** 投影：8x8 x 2 层石头 */
    private static BlockState expected(BlockPos p) {
        boolean inside = p.getX() >= MIN.getX() && p.getX() <= MAX.getX()
                && p.getZ() >= MIN.getZ() && p.getZ() <= MAX.getZ()
                && p.getY() >= MIN.getY() && p.getY() <= MAX.getY();
        return inside ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
    }

    /** 世界开始时：只有 4x4 底座 */
    private static BlockState startWorld(BlockPos p) {
        boolean base = p.getY() == MIN.getY() && p.getX() <= BASE_MAX_X && p.getZ() <= BASE_MAX_Z
                && p.getX() >= MIN.getX() && p.getZ() >= MIN.getZ();
        return base ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        GT.log("[supportext] runTest entered, ale.gt='" + System.getProperty("ale.gt") + "'");
        if (!GTFilter.enabled("supportext")) return;
        List<String> failures = new ArrayList<>();
        try (TestSingleplayerContext sp = GT.newWorld(context)) {
            GT.randomTicksOff(sp);
            sp.getServer().runCommand("gamemode creative @a");
            GT.clearArena(sp, MIN.getX() - 4, MIN.getZ() - 4, MAX.getX() + 4, MAX.getZ() + 4, MAX.getY() + 4);
            GT.setSchematicStable(context, MIN, MAX, SupportExtensionGameTest::expected);
            // 分层开/关 × 扫描顺序（X/Z 反向）：结果都要一样
            run(context, sp, failures, "layered-normal", true, false, false);
            run(context, sp, failures, "layered-reversed", true, true, true);
            run(context, sp, failures, "flat-normal", false, false, false);
            run(context, sp, failures, "flat-reversed", false, true, true);
            if (!failures.isEmpty()) throw new AssertionError("[supportext] " + failures);
        } finally {
            context.runOnClient(c -> {
                GT.disableAll();
                GT.configureCommon();
            });
            GT.removeAllPlacements(context);
            TestSchematicRegion.clear();
        }
    }

    private static void run(ClientGameTestContext context, TestSingleplayerContext sp, List<String> failures,
                            String name, boolean layered, boolean reverseX, boolean reverseZ) {
        String tag = "[supportext " + name + "]";
        context.runOnClient(c -> {
            GT.disableAll();
            GT.configureCommon();
            Configs.Core.WORK_RANGE.setDoubleValue(8.0D);
            Configs.Print.LAYERED_MODE.setBooleanValue(layered);
            Configs.Core.X_REVERSE.setBooleanValue(reverseX);
            Configs.Core.Z_REVERSE.setBooleanValue(reverseZ);
        });
        // 每个场景从同一个起点开始：清掉扩展部分，只留 4x4 底座
        sp.getServer().runOnServer(server -> {
            for (BlockPos p : BlockPos.betweenClosed(new BlockPos(MIN.getX() - 2, 64, MIN.getZ() - 2),
                    new BlockPos(MAX.getX() + 2, MAX.getY() + 2, MAX.getZ() + 2))) {
                server.overworld().setBlock(p, startWorld(p), 2 | 16);
            }
        });
        fly(context, sp, MIN.getX() + 4.0, MIN.getZ() + 4.0);
        context.runOnClient(c -> GT.enablePrint());
        try {
            int ticks = GT.waitServer(context,
                    () -> GT.mismatches(sp, MIN, MAX, SupportExtensionGameTest::expected).isEmpty(),
                    TICKS, tag + " not complete");
            GT.log(tag + " OK: all " + (MAX.getX() - MIN.getX() + 1) * (MAX.getZ() - MIN.getZ() + 1) * (MAX.getY() - MIN.getY() + 1)
                    + " blocks placed in " + ticks + " ticks");
        } catch (AssertionError e) {
            failures.add(name);
            List<String> m = GT.mismatches(sp, MIN, MAX, SupportExtensionGameTest::expected);
            GT.log(tag + " FAILED: " + m.size() + " mismatches, first: " + m.subList(0, Math.min(12, m.size())));
        }
        context.runOnClient(c -> GT.disableAll());
    }

    private static void fly(ClientGameTestContext context, TestSingleplayerContext sp, double x, double z) {
        context.runOnClient(c -> {
            if (c.player != null) {
                c.player.getAbilities().flying = true;
                c.player.onUpdateAbilities();
            }
        });
        sp.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.1f %d %.1f 0 90", x, MAX.getY() + 2, z));
        context.waitFor(c -> c.player != null && Math.abs(c.player.getX() - x) < 0.01 && c.player.getY() > MAX.getY() + 0.5, 400);
        context.runOnClient(c -> {
            c.player.getAbilities().flying = true;
            c.player.onUpdateAbilities();
        });
        context.waitTicks(20);
    }
}
