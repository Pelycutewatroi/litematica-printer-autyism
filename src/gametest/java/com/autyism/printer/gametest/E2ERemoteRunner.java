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
        try {
            Files.createDirectories(DIR);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft mc) {
        if (state == 3) return;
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
                Configs.Core.WORK_RANGE.setDoubleValue(60.0D);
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
        if (printTicks % CHECK_EVERY != 0) return;
        int bad = clientMismatches(mc);
        GT.log("[e2e] tick " + printTicks + ": client-view mismatches " + bad);
        write("e2e-progress", "state=2 tick=" + printTicks + " clientMismatches=" + bad);
        if (bad == 0 || printTicks >= BUDGET_TICKS) {
            GT.disableAll();
            write("e2e-done", "ticks=" + printTicks + " clientMismatches=" + bad);
            GT.log("[e2e] finished, server-side verification follows");
            state = 3;
            mc.stop();
        }
    }

    private static int clientMismatches(Minecraft mc) {
        int bad = 0;
        for (BlockPos p : BlockPos.betweenClosed(CastleGameTest.ORIGIN, CastleGameTest.MAX)) {
            if (mc.level.getBlockState(p) != CastleGameTest.expected(p.immutable())) bad++;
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
