package com.autyism.printer.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/**
 * 仅用于 E2E 诊断：统计客户端每 20 tick 发出的包类型，写入 e2e 目录的 packets.log。
 * 由 -Dale.packetcount=true 打开，默认关闭（不影响正常使用）。
 */
public final class PacketCounter {
    private static final Map<String, Integer> COUNTS = new HashMap<>();
    private static long windowStart = -1;
    private static Boolean enabled;

    private PacketCounter() {
    }

    private static boolean enabled() {
        if (enabled == null) enabled = Boolean.getBoolean("ale.packetcount");
        return enabled;
    }

    public static void onSend(Object packet) {
        if (!enabled() || packet == null) return;
        COUNTS.merge(packet.getClass().getSimpleName(), 1, Integer::sum);
    }

    public static void flush(long gameTick, Path out) {
        if (!enabled() || gameTick < 0) return;
        if (windowStart < 0) windowStart = gameTick;
        if (gameTick - windowStart < 20) return;
        int total = 0;
        for (int v : COUNTS.values()) total += v;
        StringBuilder sb = new StringBuilder("tick=" + gameTick + " window=" + (gameTick - windowStart) + " total=" + total + " ");
        COUNTS.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(10)
                .forEach(e -> sb.append(e.getKey()).append('=').append(e.getValue()).append(' '));
        try {
            Files.writeString(out, sb.append('\n').toString(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
        COUNTS.clear();
        windowStart = gameTick;
    }
}
