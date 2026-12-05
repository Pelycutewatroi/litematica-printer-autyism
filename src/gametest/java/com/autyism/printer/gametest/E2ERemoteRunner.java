package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 远程服务器 E2E 的客户端部分，只在 -Dale.e2e=true 时启用（runE2EClient）。
 * 流程：quickPlay 加入 CI 里的 Leaf 服务器 → 写 e2e-ready，等服务器（RCON）把玩家 tp 到城堡旁边 →
 * 打印城堡（place-in-air 关，layered 开）→ 客户端视图一致或预算用完时写 e2e-done 并退出。
 * 是否通过由 CI 通过 RCON 在服务端逐格校验（verify_castle.py），客户端结果只用于诊断。
 */
public final class E2ERemoteRunner implements ClientModInitializer {
    private static final boolean ENABLED = Boolean.getBoolean("ale.e2e");
    private static final Path DIR = Path.of(System.getProperty("ale.e2e.dir", "run/e2e"));
    private static final Vec3 STAND = new Vec3(923.5, 117.0, 717.5);
    private static final int BUDGET_TICKS = 6000;
    private static final int CHECK_EVERY = 200;
    private static final int WAIT_MAX_TICKS = 20 * 60 * 5;

    private int state = 0;   // 0 等进世界, 1 等服务器 tp 到位, 2 打印, 3 结束
    private int waited = 0;
    private int printTicks = 0;

    @Override
    public void onInitializeClient() {
        if (!ENABLED) return;
        System.setProperty("ale.packetcount", "true");
        try {
            Files.createDirectories(DIR);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private static final String ADDRESS = "127.0.0.1:25565";
    private int connectCooldown = 0;
    private int connectAttempts = 0;

    /**
     * quickPlay 不可靠：CI 上第一次启动先弹无障碍引导界面（AccessibilityOnboardingScreen），quickPlay 被它挡住，
     * 客户端一直停在标题界面渲染（见 CI 的 jstack：渲染线程一直在画 blur）。这里自己切到标题界面再直连服务器，
     * 和 MachineGameTest / ServuxProtocolGameTest 用的是同一个 ConnectScreen.startConnecting 签名。
     */
    private void connectIfNeeded(Minecraft mc) {
        if (connectCooldown > 0) { connectCooldown--; return; }
        if (mc.screen instanceof net.minecraft.client.gui.screens.AccessibilityOnboardingScreen) {
            mc.setScreen(new net.minecraft.client.gui.screens.TitleScreen(true));
            connectCooldown = 20;
            return;
        }
        if (mc.screen instanceof net.minecraft.client.gui.screens.DisconnectedScreen) {
            mc.setScreen(new net.minecraft.client.gui.screens.TitleScreen());
            connectCooldown = 100;
            return;
        }
        if (mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen && mc.getOverlay() == null && connectAttempts < 20) {
            connectAttempts++;
            connectCooldown = 100;
            GT.log("[e2e] connect attempt " + connectAttempts + " to " + ADDRESS);
            net.minecraft.client.gui.screens.ConnectScreen.startConnecting(new net.minecraft.client.gui.screens.TitleScreen(), mc,
                    net.minecraft.client.multiplayer.resolver.ServerAddress.parseString(ADDRESS),
                    new net.minecraft.client.multiplayer.ServerData("e2e", ADDRESS, net.minecraft.client.multiplayer.ServerData.Type.OTHER), false, null);
        }
    }

    private void tick(Minecraft mc) {
        if (state == 3) return;
        com.autyism.printer.utils.PacketCounter.flush(mc.level == null ? -1 : mc.level.getGameTime(), DIR.resolve("packets.log"));
        if (state == 0 && (mc.player == null || mc.level == null)) {
            connectIfNeeded(mc);
            return;
        }
        if (state == 0) {
            if (mc.player == null || mc.level == null) return;
            try {
                CastleGameTest.load();
            } catch (IOException e) {
                fail("schematic load: " + e);
                return;
            }
            write("e2e-ready", "in-world");
            GT.log("[e2e] in world, waiting for the server-side teleport");
            state = 1;
            return;
        }
        if (mc.player == null || mc.level == null) {
            fail("left the world");
            return;
        }
        hover(mc);
        if (state == 1) {
            if (waited % 100 == 0) write("e2e-progress", "state=1 waiting pos=" + mc.player.position());
            if (mc.player.position().distanceTo(STAND) < 40) {
                GT.disableAll();
                GT.configureCommon();
                Configs.Core.WORK_RANGE.setDoubleValue(0.0D); // 0 = dùng tầm tương tác thật（约 4.5），超出的放置服务端会撤回
                Configs.Placement.PLACE_BLOCKS_PER_TICK.setIntegerValue(2);
                Configs.Placement.PLACE_INTERVAL.setIntegerValue(0);
                Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
                Configs.Print.LAYERED_MODE.setBooleanValue(true);
                GT.setSchematic(CastleGameTest.ORIGIN, CastleGameTest.MAX, CastleGameTest::expected);
                GT.enablePrint();
                GT.log("[e2e] printing castle with place-in-air OFF, layered ON");
                state = 2;
            } else if (++waited > WAIT_MAX_TICKS) {
                fail("teleport never arrived");
            }
            return;
        }
        printTicks++;
        // 打印范围是服务端的触及距离（约 6 格）：城堡 50 格高，要沿着没放对的方块走过去
        if (printTicks % 20 == 0) walkToward(mc);
        if (printTicks % CHECK_EVERY != 0) return;
        int bad = clientMismatches(mc);
        GT.log("[e2e] tick " + printTicks + ": client-view mismatches " + bad + " clientPos=" + mc.player.position());
        write("e2e-progress", "state=2 tick=" + printTicks + " clientMismatches=" + bad);
        if (bad == 0 || printTicks >= BUDGET_TICKS) {
            GT.disableAll();
            write("e2e-done", "ticks=" + printTicks + " clientMismatches=" + bad);
            GT.log("[e2e] finished, server-side verification follows");
            state = 3;
            mc.stop();
        }
    }

    /** 走到离最近的没放对的方块上方（由 op 的 ALEGameTest 用 tp 命令移动，服务端认可） */
    private static void walkToward(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.player.connection == null) return;
        // 逐层从下往上：先最低的没放对的层（下层有支撑才放得上），层内取最近的
        BlockPos best = null;
        double bestKey = Double.MAX_VALUE;
        net.minecraft.world.phys.Vec3 me = mc.player.position();
        for (BlockPos p : BlockPos.betweenClosed(CastleGameTest.ORIGIN, CastleGameTest.MAX)) {
            if (mc.level.getBlockState(p) == CastleGameTest.expected(p.immutable())) continue;
            double d = me.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(p));
            double key = (p.getY() - CastleGameTest.ORIGIN.getY()) * 1_000_000.0 + d;
            if (key < bestKey) { bestKey = key; best = p.immutable(); }
        }
        if (best == null) return;
        if (me.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(best)) < 2.5 * 2.5) return;
        // 站在目标块上方一格、贴近目标：服务端按方块中心量距离（约 5.5 格内才放）
        String cmd = "tp " + mc.player.getGameProfile().name() + " " + (best.getX() + 0.5) + " " + (best.getY() + 1.0) + " " + (best.getZ() + 0.5);
        mc.player.connection.sendCommand(cmd);
        GT.log("[e2e] walk to " + best.toShortString());
    }

    private static int clientMismatches(Minecraft mc) {
        int bad = 0;
        int shown = 0;
        for (BlockPos p : BlockPos.betweenClosed(CastleGameTest.ORIGIN, CastleGameTest.MAX)) {
            net.minecraft.world.level.block.state.BlockState want = CastleGameTest.expected(p.immutable());
            if (mc.level.getBlockState(p) != want) {
                bad++;
                if (shown < 15 && (p.getY() - CastleGameTest.ORIGIN.getY()) <= 1) {
                    shown++;
                    GT.log("[e2e] wrong " + p.toShortString() + " have=" + mc.level.getBlockState(p) + " want=" + want);
                }
            }
        }
        return bad;
    }

    private static void hover(Minecraft mc) {
        mc.player.getAbilities().flying = true;
        mc.player.onUpdateAbilities();
    }

    private void fail(String reason) {
        GT.log("[e2e] FAILED: " + reason);
        write("e2e-done", "error=" + reason);
        state = 3;
        Minecraft.getInstance().stop();
    }

    private void write(String name, String text) {
        try {
            Files.writeString(DIR.resolve(name), text + "\n");
        } catch (IOException e) {
            GT.log("[e2e] cannot write " + name + ": " + e);
        }
    }
}
