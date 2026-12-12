package com.autyism.printer.gametest;

import com.autyism.printer.config.Configs;
import com.autyism.printer.handler.ModuleManager;
import com.autyism.printer.printer.ActionManager;
import com.autyism.printer.printer.TickTrace;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import com.autyism.printer.utils.LitematicaUtils;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

import static com.autyism.printer.gametest.Fix18GameTest.*;

public final class PrinterBenchmark {
    private static final com.sun.management.ThreadMXBean CPU =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long[] scan = new long[1024], tick = new long[1024];
    private static long start, allocated, cpu, bytes, nanos, peak;
    private static int samples, queued;
    private static boolean active;

    public static void begin() {
        if (!active) return;
        TickTrace.reset();
        allocated = CPU.getCurrentThreadAllocatedBytes();
        cpu = CPU.getCurrentThreadCpuTime();
        start = System.nanoTime();
    }

    public static void end() {
        if (!active || samples >= tick.length) return;
        tick[samples] = System.nanoTime() - start;
        scan[samples++] = TickTrace.iterNanos;
        nanos += CPU.getCurrentThreadCpuTime() - cpu;
        bytes += CPU.getCurrentThreadAllocatedBytes() - allocated;
        peak = Math.max(peak, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        if (ActionManager.INSTANCE.target != null) queued = 1;
    }

    private static int sections() {
        var index = ModuleManager.PRINT.loadedProgressIndex();
        try {
            var field = index.getClass().getDeclaredField("sections");
            field.setAccessible(true);
            return ((java.util.Map<?, ?>) field.get(index)).size();
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static long retained() {
        System.gc(); // Test client only, strictly outside the sampling interval.
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576;
    }

    private static String percentiles(long[] data) {
        Arrays.sort(data, 0, samples);
        return data[(samples - 1) / 2] / 1000 + "/" + data[(samples * 95 - 1) / 100] / 1000
                + "/" + data[(samples * 99 - 1) / 100] / 1000;
    }

    private static void multiRegion(ClientGameTestContext ctx, TestSingleplayerContext sp, BlockPos origin) {
        // Capture above the arena. The new placement has a local cube and 32,768 distant blocks.
        TestSchematicRegion.clear();
        var source = origin.above(16);
        var far = source.offset(15, 0, 0);
        var end = far.offset(63, 7, 63);
        sp.getServer().runOnServer(s -> {
            for (var p : BlockPos.betweenClosed(source, source.offset(2, 2, 2)))
                s.overworld().setBlock(p, STONE, 2 | 16);
            for (var p : BlockPos.betweenClosed(far, end)) s.overworld().setBlock(p, STONE, 2 | 16);
        });
        GT.captureAndPlace(ctx, sp, source, source.offset(2, 2, 2), origin, "bench_near",
                new fi.dy.masa.litematica.selection.Box(far, end, "bench_far"));
        GT.waitSchematicBlock(ctx, origin.above(2), STONE.getBlock());
        GT.waitSchematicBlock(ctx, far.below(16).east(), STONE.getBlock());
        int regions = ctx.computeOnClient(c -> {
            int found = LitematicaUtils.getSchematicWorkBoxes().size();
            for (var pos : BlockPos.betweenClosed(origin, origin.offset(2, 2, 2))) {
                if (!LitematicaUtils.getBlockState(pos).is(Blocks.STONE))
                    throw new AssertionError("near projection missing at " + pos + " state=" + LitematicaUtils.getBlockState(pos));
            }
            return found;
        });
        if (regions != 2) throw new AssertionError("regions=" + regions);
        GT.log("[memory] real schematic regions=" + regions + " distant=32768");
        ctx.waitTicks(20);
    }

    // Làm nóng, đo đối chứng, khoảng trống ở xa, hai vùng và thay bản chiếu.

    static void run(ClientGameTestContext ctx) {
        if (!TickTrace.ENABLED) throw new AssertionError("benchmark requires -Pdebugstall=true");
        try (var sp = GT.newWorld(ctx)) {
            setup(ctx, sp);
            sp.getServer().runCommand("gamemode creative @a");
            BlockPos min = new BlockPos(201, 64, 199), max = min.offset(2, 2, 2);
            for (int round = 0; round < 5; ++round) {
                boolean distant = round == 2 || round == 3;
                BlockPos far = min.offset(15, 0, 0);
                sp.getServer().runOnServer(s -> {
                    for (var p : BlockPos.betweenClosed(min, max))
                        s.overworld().setBlockAndUpdate(p, distant && p.getY() == 64 ? STONE : AIR);
                });
                if (round == 3) {
                    multiRegion(ctx, sp, min);
                } else {
                    if (round == 4) {
                        GT.removeAllPlacements(ctx);
                        ctx.waitTicks(30);
                    }
                    GT.setSchematicStable(ctx, min, new BlockPos(216, 66, 201),
                            p -> p.getX() <= 203 || distant && p.equals(far) ? STONE : AIR);
                }
                long heapBefore = retained();
                ctx.runOnClient(c -> {
                    Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
                    samples = queued = 0;
                    nanos = bytes = peak = 0;
                    GT.enablePrint();
                    active = true;
                });
                long wall = System.nanoTime();
                ctx.waitTicks(round == 3 ? 800 : 120);
                ctx.runOnClient(c -> {
                    active = false;
                    GT.disableAll();
                });
                double seconds = (System.nanoTime() - wall) / 1e9;
                long heapAfter = retained();
                int cached = ctx.computeOnClient(c -> sections());
                GT.log("[memory] round=" + round + " heap_mib=" + heapBefore + "->" + heapAfter + " sections=" + cached);
                if (round == 4 && cached > 2 && !GTFilter.enabled("baseline"))
                    throw new AssertionError("stale sections=" + cached);
                if (distant && !get(sp, far).isAir()) throw new AssertionError("out of range placement");
                int missing = GT.mismatches(sp, distant ? min.above() : min, max, p -> STONE).size();
                int total = distant ? 18 : 27;
                if (samples == 0) throw new AssertionError("no printer ticks");
                GT.log(String.format(Locale.ROOT,
                        "[bench] round=%d samples=%d correct=%d/%d rate=%.2f/s scan_us=%s tick_us=%s cpu_ms=%.2f alloc_KiB_s=%.2f peak_heap_MiB=%.1f queued_max=%d",
                        round, samples, total - missing, total, (total - missing) / seconds,
                        percentiles(scan), percentiles(tick), nanos / 1e6, bytes / 1024.0 / seconds, peak / 1048576.0, queued));
                if (missing != 0 && !GTFilter.enabled("baseline")) {
                    if (round == 3) GT.log("[memory] multi-region remaining=" + GT.mismatches(sp, min.above(), max, p -> STONE));
                    throw new AssertionError("missed " + missing);
                }
            }
        } finally {
            active = false;
            ctx.runOnClient(c -> GT.disableAll());
            TestSchematicRegion.clear();
        }
        int remaining = ctx.computeOnClient(c -> sections());
        GT.log("[memory] after close sections=" + remaining);
        if (!GTFilter.enabled("baseline") && remaining != 0) throw new AssertionError("world retained");
    }
}
