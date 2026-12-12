package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import com.autyism.printer.enums.IterationOrderType;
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
 * 扩出去的格子在扫描当时没有可贴的面（关掉“空中放置”时必须等邻居被服务端确认）。
 * 矩阵：空中放置 开/关 × 6 种扫描顺序 × 分层 开/关；每一种都要把投影全部放对、不多放、不重复放。
 */
@SuppressWarnings("UnstableApiUsage")
public final class SupportExtensionGameTest implements FabricClientGameTest {
    private static final BlockPos MIN = new BlockPos(900, 65, 700);
    private static final BlockPos MAX = new BlockPos(915, 70, 707);
    /** 1 格宽的一条长链（只有最前面一格贴着 8x8 块）：必须一格一格顺着放 */
    private static final int STRIP_MAX_X = 915;
    /** 从 8x8 顶层往上的一根柱子：纵向的依赖链 */
    private static final int PILLAR_X = 900;
    private static final int PILLAR_TOP = 70;
    private static final int BASE_MAX_X = 903;
    private static final int BASE_MAX_Z = 703;
    private static final int TICKS = 1200;

    /** 投影：8x8 x 2 层石头 */
    private static BlockState expected(BlockPos p) {
        boolean block = p.getX() >= MIN.getX() && p.getX() <= 907
                && p.getZ() >= MIN.getZ() && p.getZ() <= 707
                && p.getY() >= MIN.getY() && p.getY() <= 66;
        boolean strip = p.getZ() == MIN.getZ() && p.getY() == MIN.getY() && p.getX() > 907 && p.getX() <= STRIP_MAX_X;
        boolean pillar = p.getX() == PILLAR_X && p.getZ() == MIN.getZ() && p.getY() > 66 && p.getY() <= PILLAR_TOP;
        return block || strip || pillar ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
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
            // 空中放置关（玩家的真实情况：必须贴着已有的方块放）：每种扫描顺序 × 分层开/关
            for (IterationOrderType order : IterationOrderType.values()) {
                for (boolean layered : new boolean[]{true, false}) {
                    run(context, sp, failures, "noair/" + order + "/" + (layered ? "layered" : "flat"),
                            false, layered, order, false, false, false);
                }
            }
            // 反向扫描（X/Y/Z 全部反过来）：两种分层
            for (boolean layered : new boolean[]{true, false}) {
                run(context, sp, failures, "noair/XZY-reversed/" + (layered ? "layered" : "flat"),
                        false, layered, IterationOrderType.XZY, true, true, true);
            }
            // 空中放置开（默认）：作为对照
            run(context, sp, failures, "air/XZY/layered", true, true, IterationOrderType.XZY, false, false, false);
            if (!failures.isEmpty()) throw new AssertionError("[supportext] " + failures.size() + " failing case(s): " + failures);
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
                            String name, boolean placeInAir, boolean layered, IterationOrderType order,
                            boolean reverseX, boolean reverseY, boolean reverseZ) {
        String tag = "[supportext " + name + "]";
        context.runOnClient(c -> {
            GT.disableAll();
            GT.configureCommon();
            Configs.Core.WORK_RANGE.setDoubleValue(22.0D);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(placeInAir);
            Configs.Print.LAYERED_MODE.setBooleanValue(layered);
            Configs.Core.ITERATION_ORDER.setOptionListValue(order);
            Configs.Core.X_REVERSE.setBooleanValue(reverseX);
            Configs.Core.Y_REVERSE.setBooleanValue(reverseY);
            Configs.Core.Z_REVERSE.setBooleanValue(reverseZ);
        });
        // 每个场景从同一个起点开始：清掉扩展部分，只留 4x4 底座
        sp.getServer().runOnServer(server -> {
            for (BlockPos p : BlockPos.betweenClosed(new BlockPos(MIN.getX() - 2, 64, MIN.getZ() - 2),
                    new BlockPos(MAX.getX() + 2, MAX.getY() + 2, MAX.getZ() + 2))) {
                server.overworld().setBlock(p, startWorld(p), 2 | 16);
            }
        });
        // Stand beyond both exposed faces so the entire extension, including the strip, is clickable.
        fly(context, sp, 916.0, 708.0);
        context.runOnClient(c -> GT.enablePrint());
        int wanted = 0;
        for (BlockPos q : BlockPos.betweenClosed(MIN, MAX)) {
            if (!expected(q.immutable()).isAir()) wanted++;
        }
        try {
            int ticks = GT.waitServer(context,
                    () -> GT.mismatches(sp, MIN, MAX, SupportExtensionGameTest::expected).isEmpty(),
                    TICKS, tag + " not complete");
            GT.log(tag + " OK: all " + wanted + " schematic blocks placed in " + ticks + " ticks");
        } catch (AssertionError e) {
            failures.add(name);
            List<String> m = GT.mismatches(sp, MIN, MAX, SupportExtensionGameTest::expected);
            GT.log(tag + " FAILED: " + m.size() + " of " + wanted + " mismatches, first: " + m.subList(0, Math.min(12, m.size())));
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
