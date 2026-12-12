package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import com.autyism.printer.enums.IterationOrderType;
import com.autyism.printer.printer.ActionManager;
import com.autyism.printer.printer.PlayerLook;
import com.autyism.printer.utils.PacketUtils;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 朝向由视角决定的方块（熔炉 / 蜂巢 / 营火 / 饰纹陶罐 / 发射器 / 木桶 / 讲台）在两种真实场景里必须放对：
 * <ol>
 *     <li>脚下有支撑：以前只点 facing 那一面（那一面是空气），整排放不上或放错；</li>
 *     <li>没有支撑、靠旁边已经放好的方块接出去（悬空的一排）：以前同样只点 facing 一面，接不出去。</li>
 * </ol>
 * 矩阵：不空中放置 × 两种扫描顺序 × 分层；外加空中放置对照组。
 */
@SuppressWarnings("UnstableApiUsage")
public final class OrientedSupportGameTest implements FabricClientGameTest {
    private static final BlockPos BASE = new BlockPos(1400, 64, 900);
    private static final BlockPos MIN = BASE;
    private static final BlockPos MAX = BASE.offset(5, 2, 4);
    private static final int TICKS = 1600;

    /** z=0、y=65 的一排：脚下（y=64）有石头支撑，facing 那一面（北边 z=-1）是空气 */
    private static BlockState grounded(int dx) {
        return switch (dx) {
            case 0 -> Blocks.FURNACE.defaultBlockState();
            case 1 -> Blocks.BEEHIVE.defaultBlockState();
            case 2 -> Blocks.CAMPFIRE.defaultBlockState();
            case 3 -> Blocks.DECORATED_POT.defaultBlockState();
            case 4 -> Blocks.DISPENSER.defaultBlockState();
            case 5 -> Blocks.BARREL.defaultBlockState();
            default -> Blocks.AIR.defaultBlockState();
        };
    }

    /** z=4、y=66 的一排：从西边 x=0 的石头柱子往东接出去，脚下（y=65）是空气 */
    private static BlockState floating(int dx) {
        return switch (dx) {
            case 1 -> Blocks.FURNACE.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
            case 2 -> Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.FACING, Direction.EAST);
            case 3 -> Blocks.DISPENSER.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.EAST);
            case 4 -> Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.EAST);
            default -> Blocks.AIR.defaultBlockState();
        };
    }

    private static BlockState expected(BlockPos p) {
        int dx = p.getX() - BASE.getX();
        int dy = p.getY() - BASE.getY();
        int dz = p.getZ() - BASE.getZ();
        // 有支撑的一排 + 脚下的石头地板
        if (dz == 0 && dy == 0 && dx >= 0 && dx <= 5) return Blocks.STONE.defaultBlockState();
        if (dz == 0 && dy == 1 && dx >= 0 && dx <= 5) return grounded(dx);
        // 悬空的一排：x=0 的石头柱子，y=66 从 x=1..4 接出去
        if (dz == 4 && dx == 0 && dy >= 0 && dy <= 2) return Blocks.STONE.defaultBlockState();
        if (dz == 4 && dy == 2 && dx >= 1 && dx <= 4) return floating(dx);
        return Blocks.AIR.defaultBlockState();
    }

    /** Từ fix11, gói có thể mang thêm góc nhìn nhưng không được thêm hoặc đổi tọa độ. */
    private static void checkMovePacketRewrite() {
        PlayerLook saved = ActionManager.INSTANCE.look;
        try {
            ActionManager.INSTANCE.look = new PlayerLook(90.0F, 20.0F);
            ServerboundMovePlayerPacket pos = new ServerboundMovePlayerPacket.Pos(1.0D, 2.0D, 3.0D, true, false);
            Packet<?> fixedPos = PacketUtils.getFixedPacket(pos);
            if (!(fixedPos instanceof ServerboundMovePlayerPacket.PosRot moved)
                    || !moved.hasPosition() || moved.getX(0) != 1 || moved.getY(0) != 2 || moved.getZ(0) != 3
                    || !moved.isOnGround() || moved.horizontalCollision()
                    || moved.getYRot(0) != 90 || moved.getXRot(0) != 20)
                throw new AssertionError("Pos lost coordinates, flags or rotation");

            ServerboundMovePlayerPacket status = new ServerboundMovePlayerPacket.StatusOnly(false, true);
            if (!(PacketUtils.getFixedPacket(status) instanceof ServerboundMovePlayerPacket.Rot turn)
                    || turn.hasPosition() || turn.isOnGround() || !turn.horizontalCollision()
                    || turn.getYRot(0) != 90 || turn.getXRot(0) != 20)
                throw new AssertionError("StatusOnly gained coordinates or lost flags/rotation");

            ServerboundMovePlayerPacket rot = new ServerboundMovePlayerPacket.Rot(0.0F, 0.0F, true, false);
            Packet<?> fixedRot = PacketUtils.getFixedPacket(rot);
            if (!(fixedRot instanceof ServerboundMovePlayerPacket.Rot r)
                    || Math.abs(r.getYRot(0.0F) - 90.0F) > 1.0E-3F
                    || Math.abs(r.getXRot(0.0F) - 20.0F) > 1.0E-3F) {
                throw new AssertionError("Rot 没有被换成假视角");
            }

            ServerboundMovePlayerPacket posRot = new ServerboundMovePlayerPacket.PosRot(1.0D, 2.0D, 3.0D, 0.0F, 0.0F, true, false);
            Packet<?> fixedPosRot = PacketUtils.getFixedPacket(posRot);
            if (!(fixedPosRot instanceof ServerboundMovePlayerPacket.PosRot pr)
                    || Math.abs(pr.getX(0.0D) - 1.0D) > 1.0E-9D
                    || Math.abs(pr.getY(0.0D) - 2.0D) > 1.0E-9D
                    || Math.abs(pr.getZ(0.0D) - 3.0D) > 1.0E-9D
                    || Math.abs(pr.getYRot(0.0F) - 90.0F) > 1.0E-3F) {
                throw new AssertionError("PosRot 的坐标 / 假视角不对");
            }
        } finally {
            ActionManager.INSTANCE.look = saved;
        }
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        GT.log("[oriented] runTest entered, ale.gt='" + System.getProperty("ale.gt") + "'");
        if (!GTFilter.enabled("oriented")) return;
        checkMovePacketRewrite();
        List<String> failures = new ArrayList<>();
        try (TestSingleplayerContext sp = GT.newWorld(context)) {
            GT.randomTicksOff(sp);
            sp.getServer().runCommand("gamemode creative @a");
            GT.clearArena(sp, BASE.getX() - 4, BASE.getZ() - 4, MAX.getX() + 4, MAX.getZ() + 4, MAX.getY() + 4);
            GT.setSchematicStable(context, MIN, MAX, OrientedSupportGameTest::expected);
            for (IterationOrderType order : new IterationOrderType[]{IterationOrderType.XZY, IterationOrderType.ZYX}) {
                run(context, sp, failures, "noair/" + order, false, true, order, false, false);
            }
            run(context, sp, failures, "air/XZY", true, true, IterationOrderType.XZY, false, false);
            if (!failures.isEmpty()) throw new AssertionError("[oriented] " + failures.size() + " failing case(s): " + failures);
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
                            boolean reverseX, boolean reverseZ) {
        String tag = "[oriented " + name + "]";
        context.runOnClient(c -> {
            GT.disableAll();
            GT.configureCommon();
            Configs.Core.WORK_RANGE.setDoubleValue(16.0D);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(placeInAir);
            Configs.Print.LAYERED_MODE.setBooleanValue(layered);
            Configs.Core.ITERATION_ORDER.setOptionListValue(order);
            Configs.Core.X_REVERSE.setBooleanValue(reverseX);
            Configs.Core.Y_REVERSE.setBooleanValue(false);
            Configs.Core.Z_REVERSE.setBooleanValue(reverseZ);
        });
        // 每个场景从空地开始：清掉测试区域（y=63 基岩地面）
        sp.getServer().runOnServer(server -> {
            for (BlockPos p : BlockPos.betweenClosed(new BlockPos(MIN.getX() - 2, BASE.getY(), MIN.getZ() - 2),
                    new BlockPos(MAX.getX() + 2, MAX.getY() + 2, MAX.getZ() + 2))) {
                server.overworld().setBlock(p, Blocks.AIR.defaultBlockState(), 2 | 16);
            }
        });
        fly(context, sp);
        context.runOnClient(c -> GT.enablePrint());
        int wanted = 0;
        for (BlockPos q : BlockPos.betweenClosed(MIN, MAX)) {
            if (!expected(q.immutable()).isAir()) wanted++;
        }
        try {
            int ticks = GT.waitServer(context,
                    () -> GT.mismatches(sp, MIN, MAX, OrientedSupportGameTest::expected).isEmpty(),
                    TICKS, tag + " not complete");
            GT.log(tag + " OK: all " + wanted + " blocks placed in " + ticks + " ticks");
        } catch (AssertionError e) {
            failures.add(name);
            List<String> m = GT.mismatches(sp, MIN, MAX, OrientedSupportGameTest::expected);
            GT.log(tag + " FAILED: " + m.size() + " of " + wanted + " mismatches, first: " + m.subList(0, Math.min(12, m.size())));
        }
        context.runOnClient(c -> GT.disableAll());
    }

    private static void fly(ClientGameTestContext context, TestSingleplayerContext sp) {
        double x = BASE.getX() + 2.5, z = BASE.getZ() + 2.0;
        int y = BASE.getY() + 6;
        context.runOnClient(c -> {
            if (c.player != null) {
                c.player.getAbilities().flying = true;
                c.player.onUpdateAbilities();
            }
        });
        sp.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.1f %d %.1f 0 90", x, y, z));
        context.waitFor(c -> c.player != null && Math.abs(c.player.getX() - x) < 0.01 && Math.abs(c.player.getZ() - z) < 0.01, 400);
        context.runOnClient(c -> {
            c.player.getAbilities().flying = true;
            c.player.onUpdateAbilities();
        });
        context.waitTicks(20);
    }
}
