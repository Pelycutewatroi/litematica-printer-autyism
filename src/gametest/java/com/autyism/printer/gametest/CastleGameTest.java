package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import com.autyism.printer.handler.ModuleManager;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 真实投影测试：MedievalCastle-from-abfielder.litematic（47x50x34，6092 个非空气方块，168 种 palette）。
 * 世界从空的基岩地面开始，打印机必须自己把整座城堡打完；每个 tick 检查一次（每 20 tick 对比整个体积）。
 * 资源 castle_schematic.txt 由 .litematic 解码生成（P=调色板，B=非空气方块 x y z paletteIndex）。
 */
@SuppressWarnings({"UnstableApiUsage", "unchecked", "rawtypes"})
public final class CastleGameTest implements FabricClientGameTest {
    static final int SX = 47, SY = 50, SZ = 34;
    static final BlockPos ORIGIN = new BlockPos(900, 64, 700);
    static final BlockPos MAX = ORIGIN.offset(SX - 1, SY - 1, SZ - 1);
    // Allow time for aim delivery and rotation. Still require every state, including air.
    private static final int TICKS = 5 * 6092;
    private static final int CHECK_EVERY = 20;

    static BlockState[] want;   // 体积索引 x + z*SX + y*SX*SZ -> 期望状态（空气也写明）
    private static int nonAir;

    private static int index(int x, int y, int z) {
        return x + z * SX + y * SX * SZ;
    }

    static BlockState expected(BlockPos p) {
        int x = p.getX() - ORIGIN.getX(), y = p.getY() - ORIGIN.getY(), z = p.getZ() - ORIGIN.getZ();
        if (x < 0 || y < 0 || z < 0 || x >= SX || y >= SY || z >= SZ) return Blocks.AIR.defaultBlockState();
        return want[index(x, y, z)];
    }

    private static BlockState withProp(BlockState s, Property p, String v) {
        java.util.Optional opt = p.getValue(v);
        return opt.isPresent() ? s.setValue(p, (Comparable) opt.get()) : s;
    }

    static void load() throws IOException {
        Map<String, Block> blocks = new HashMap<>();
        for (Block b : BuiltInRegistries.BLOCK) blocks.put(BuiltInRegistries.BLOCK.getKey(b).toString(), b);
        List<String> lines;
        try (InputStream in = CastleGameTest.class.getResourceAsStream("/castle_schematic.txt")) {
            if (in == null) throw new IOException("castle_schematic.txt missing from gametest resources");
            lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).lines().toList();
        }
        Map<Integer, BlockState> palette = new HashMap<>();
        for (String line : lines) {
            if (!line.startsWith("P ")) continue;
            String[] parts = line.split(" ", 4);
            int idx = Integer.parseInt(parts[1]);
            Block b = blocks.get(parts[2]);
            if (b == null) throw new IOException("unknown block in schematic: " + parts[2]);
            BlockState s = b.defaultBlockState();
            if (!"-".equals(parts[3])) {
                for (String kv : parts[3].split(";")) {
                    int eq = kv.indexOf('=');
                    Property p = b.getStateDefinition().getProperty(kv.substring(0, eq));
                    if (p != null) s = withProp(s, p, kv.substring(eq + 1));
                }
            }
            palette.put(idx, s);
        }
        want = new BlockState[SX * SY * SZ];
        java.util.Arrays.fill(want, Blocks.AIR.defaultBlockState());
        nonAir = 0;
        for (String line : lines) {
            if (!line.startsWith("B ")) continue;
            String[] p = line.split(" ");
            BlockState s = palette.get(Integer.parseInt(p[4]));
            if (s == null) throw new IOException("bad palette index: " + p[4]);
            want[index(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]))] = s;
            nonAir++;
        }
    }

    /** 服务端对比整个体积，返回不一致的个数 */
    private static int mismatchCount(TestSingleplayerContext sp, List<String> sample, Map<String, Integer> hist) {
        return sp.getServer().computeOnServer(server -> {
            int bad = 0;
            for (int y = 0; y < SY; y++) for (int z = 0; z < SZ; z++) for (int x = 0; x < SX; x++) {
                BlockPos p = ORIGIN.offset(x, y, z);
                BlockState state = server.overworld().getBlockState(p);
                BlockState w = want[index(x, y, z)];
                if (state != w) {
                    bad++;
                    if (hist != null) {
                        String key = "want " + BuiltInRegistries.BLOCK.getKey(w.getBlock()).getPath()
                                + " got " + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                        hist.merge(key, 1, Integer::sum);
                    }
                    if (sample != null && sample.size() < 20) sample.add(p.toShortString() + "=" + state + " (want " + w + ")");
                }
            }
            return bad;
        });
    }

    /** 对前 8 个不一致的方块，列出 6 个相邻面：世界里是什么、投影里是什么 */
    private static void diagnose(ClientGameTestContext context, TestSingleplayerContext sp, String tag) {
        int[][] dirs = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
        String[] dn = {"+x","-x","+y","-y","+z","-z"};
        List<BlockPos> badPos = new ArrayList<>();
        List<String> out = sp.getServer().computeOnServer(server -> {
            List<String> r = new ArrayList<>();
            int found = 0;
            outer:
            for (int y = 0; y < SY; y++) for (int z = 0; z < SZ; z++) for (int x = 0; x < SX; x++) {
                BlockPos p = ORIGIN.offset(x, y, z);
                BlockState w = want[index(x, y, z)];
                if (server.overworld().getBlockState(p) == w) continue;
                StringBuilder sb = new StringBuilder();
                sb.append(p.toShortString()).append(" want=").append(BuiltInRegistries.BLOCK.getKey(w.getBlock()).getPath());
                for (int d = 0; d < 6; d++) {
                    BlockPos q = p.offset(dirs[d][0], dirs[d][1], dirs[d][2]);
                    BlockState ws = server.overworld().getBlockState(q);
                    int qx = q.getX() - ORIGIN.getX(), qy = q.getY() - ORIGIN.getY(), qz = q.getZ() - ORIGIN.getZ();
                    boolean schemSolid = qx >= 0 && qy >= 0 && qz >= 0 && qx < SX && qy < SY && qz < SZ && !want[index(qx, qy, qz)].isAir();
                    sb.append(" | ").append(dn[d]).append(":world=").append(ws.isAir() ? "air" : BuiltInRegistries.BLOCK.getKey(ws.getBlock()).getPath())
                            .append(schemSolid ? "(schem-solid)" : "");
                }
                r.add(sb.toString());
                badPos.add(p.immutable());
                if (++found >= 8) break outer;
            }
            return r;
        });
        for (String line : out) GT.log(tag + " DIAG " + line);
        for (BlockPos bp : badPos) {
            String dbg = context.computeOnClient(c -> ModuleManager.PRINT.debugPos(bp) + " queued=" + ModuleManager.PRINT.debugQueuedCount(bp) + " lastQueue=" + ModuleManager.PRINT.debugQueuedInfo(bp));
            GT.log(tag + " POS " + bp.toShortString() + " " + dbg);
        }
        final int stuckY = ORIGIN.getY() + 26;
        List<BlockPos> topPos = new ArrayList<>();
        List<String> hist = sp.getServer().computeOnServer(server -> {
            List<String> r = new ArrayList<>();
            java.util.TreeMap<Integer, Integer> yh = new java.util.TreeMap<>();
            for (int y = 0; y < SY; y++) for (int z = 0; z < SZ; z++) for (int x = 0; x < SX; x++) {
                BlockPos p = ORIGIN.offset(x, y, z);
                BlockState w = want[index(x, y, z)];
                BlockState have = server.overworld().getBlockState(p);
                if (have == w) continue;
                yh.merge(p.getY(), 1, Integer::sum);
                if (p.getY() == stuckY && topPos.size() < 8) {
                    topPos.add(p.immutable());
                    r.add(p.toShortString() + " want=" + BuiltInRegistries.BLOCK.getKey(w.getBlock()).getPath() + " have=" + BuiltInRegistries.BLOCK.getKey(have.getBlock()).getPath());
                }
            }
            r.add(0, "ymismatch=" + yh);
            return r;
        });
        for (String line : hist) GT.log(tag + " HIST " + line);
        for (BlockPos bp : topPos) {
            String dbg = context.computeOnClient(c -> ModuleManager.PRINT.debugPos(bp) + " queued=" + ModuleManager.PRINT.debugQueuedCount(bp) + " lastQueue=" + ModuleManager.PRINT.debugQueuedInfo(bp));
            GT.log(tag + " TOP " + bp.toShortString() + " " + dbg);
        }
        String state = context.computeOnClient(c -> String.valueOf(ModuleManager.PRINT.debugState()));
        GT.log(tag + " printer state: " + state);
    }

    /** 清空城堡区域：y=63 是草方块地面（真实地形；短草需要泥土/草方块才能长），上方空气 */
    private static void clearCastleArena(TestSingleplayerContext sp) {
        sp.getServer().runOnServer(server -> {
            for (int x = ORIGIN.getX() - 4; x <= MAX.getX() + 4; x++) {
                for (int z = ORIGIN.getZ() - 4; z <= MAX.getZ() + 4; z++) {
                    server.overworld().setBlockAndUpdate(new BlockPos(x, 63, z), Blocks.GRASS_BLOCK.defaultBlockState());
                    for (int y = 64; y <= MAX.getY() + 4; y++) {
                        server.overworld().setBlockAndUpdate(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                }
            }
        });
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        GT.log("[castle] runTest entered, ale.gt='" + System.getProperty("ale.gt") + "'");
        if (!GTFilter.enabled("castle")) return;
        try {
            load();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        GT.log("[castle] loaded: " + nonAir + " non-air blocks in " + SX + "x" + SY + "x" + SZ);
        List<String> failures = new ArrayList<>();
        try (TestSingleplayerContext sp = GT.newWorld(context)) {
            GT.randomTicksOff(sp);
            sp.getServer().runCommand("gamemode creative @a");
            GT.setSchematicStable(context, ORIGIN, MAX, CastleGameTest::expected);
            run(context, sp, failures, "default", true, true);
            run(context, sp, failures, "noair-layered", false, true);
            if (!failures.isEmpty()) throw new AssertionError("[castle] failing case(s): " + failures);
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
                            String name, boolean placeInAir, boolean layered) {
        context.runOnClient(c -> ModuleManager.PRINT.debugResetDiag());
        String tag = "[castle " + name + "]";
        context.runOnClient(c -> {
            GT.disableAll();
            GT.configureCommon();
            Configs.Core.WORK_RANGE.setDoubleValue(60.0D);
            Configs.Print.PLACE_IN_AIR.setBooleanValue(placeInAir);
            Configs.Print.LAYERED_MODE.setBooleanValue(layered);
        });
        // 每个场景从空地开始：清空城堡所在区域（y=63 基岩地面）
        clearCastleArena(sp);
        fly(context, sp, ORIGIN.getX() + 23.5, MAX.getY() + 3.0, ORIGIN.getZ() + 17.5);
        context.runOnClient(c -> GT.enablePrint());
        int lastLeft = Integer.MAX_VALUE, idleChecks = 0, view = 0;
        int left = -1;
        int tick;
        for (tick = 0; tick <= TICKS; tick++) {
            if (tick % CHECK_EVERY == 0) {
                left = mismatchCount(sp, null, null);
                if (left == 0) break;
                if (left < lastLeft) idleChecks = 0;
                else idleChecks++;
                lastLeft = left;
                // A fixed overhead view cannot face all four stair directions or see every side.
                if (!placeInAir && idleChecks == 4) {
                    idleChecks = 0;
                    int step = view++ % 8;
                    double angle = Math.PI * step / 4;
                    Integer y = context.computeOnClient(c -> ModuleManager.PRINT.getCurrentLayer());
                    fly(context, sp, ORIGIN.getX() + 23.5 + 28 * Math.cos(angle),
                            Math.min(MAX.getY() + 2, (y == null ? ORIGIN.getY() : y) + 6),
                            ORIGIN.getZ() + 17.5 + 24 * Math.sin(angle));
                }
                if (tick % 1000 == 0) GT.log(tag + " tick " + tick + ": " + left + " mismatches");
            }
            context.waitTick();
        }
        if (left == 0) {
            GT.log(tag + " OK: all " + nonAir + " blocks placed in " + tick + " ticks");
        } else {
            failures.add(name);
            List<String> sample = new ArrayList<>();
            Map<String, Integer> hist = new java.util.TreeMap<>();
            left = mismatchCount(sp, sample, hist);
            GT.log(tag + " FAILED: " + left + " mismatches after " + TICKS + " ticks, by kind: " + hist);
            GT.log(tag + " first: " + sample);
            diagnose(context, sp, tag);
        }
        context.runOnClient(c -> GT.disableAll());
    }

    private static void fly(ClientGameTestContext context, TestSingleplayerContext sp, double x, double y, double z) {
        context.runOnClient(c -> {
            if (c.player != null) {
                c.player.getAbilities().flying = true;
                c.player.onUpdateAbilities();
            }
        });
        sp.getServer().runCommand(String.format(Locale.ROOT, "tp @a %.1f %.1f %.1f 0 90", x, y, z));
        context.waitFor(c -> c.player != null && Math.abs(c.player.getX() - x) < 0.01 && Math.abs(c.player.getY() - y) < 0.01, 400);
        context.runOnClient(c -> {
            c.player.getAbilities().flying = true;
            c.player.onUpdateAbilities();
        });
        context.waitTicks(20);
    }
}
