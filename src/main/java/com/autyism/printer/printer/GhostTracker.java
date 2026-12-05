package com.autyism.printer.printer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Block ảo: printer đặt cục bộ (dự đoán phía client) rồi gửi gói, nhưng server có thể bỏ qua gói
 * (Grim / plugin chặn) và không gửi block update để gỡ. Block ảo còn lại chắn đường người chơi (khóa vị trí).
 * Chỉ giữ block dự đoán khi server gửi block update xác nhận; nếu quá CONFIRM_TIMEOUT_TICKS mà chưa có, hoàn tác về trạng thái cũ.
 */
public final class GhostTracker {
    private static final int CONFIRM_TIMEOUT_TICKS = 60;

    private static final class Ghost {
        final BlockPos pos;
        final BlockState before;
        final BlockState predicted;
        final int tick;

        Ghost(BlockPos pos, BlockState before, BlockState predicted, int tick) {
            this.pos = pos;
            this.before = before;
            this.predicted = predicted;
            this.tick = tick;
        }
    }

    private static final List<Ghost> ghosts = new ArrayList<>();
    private static final Map<BlockPos, Integer> confirmedTick = new HashMap<>();
    private static int lastTick;

    private GhostTracker() {
    }

    public static void record(BlockPos pos, BlockState before, BlockState predicted, int tick) {
        if (before == null || predicted == null || before.equals(predicted)) return;
        ghosts.add(new Ghost(pos.immutable(), before, predicted, tick));
    }

    /** Gọi từ mixin khi server gửi block update: vị trí này đã được server xác nhận */
    public static void onBlockUpdate(BlockPos pos) {
        confirmedTick.put(pos.immutable(), lastTick);
    }

    public static void tick(int now) {
        lastTick = now;
        if (confirmedTick.size() > 2048) confirmedTick.clear();
        if (ghosts.isEmpty()) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            ghosts.clear();
            return;
        }
        Iterator<Ghost> it = ghosts.iterator();
        while (it.hasNext()) {
            Ghost g = it.next();
            if (now - g.tick < CONFIRM_TIMEOUT_TICKS) continue;
            Integer c = confirmedTick.get(g.pos);
            boolean confirmed = c != null && c >= g.tick;
            // chỉ hoàn tác khi block phía client vẫn đúng là block dự đoán (tránh ghi đè thay đổi khác)
            if (!confirmed && level.getBlockState(g.pos).equals(g.predicted)) {
                level.setBlock(g.pos, g.before, 3);
            }
            it.remove();
        }
    }
}
