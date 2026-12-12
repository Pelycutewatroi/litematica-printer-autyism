package com.autyism.printer.printer;

import lombok.Setter;
import com.autyism.printer.Reference;
import com.autyism.printer.config.Configs;
import com.autyism.printer.mixin.extension.MultiPlayerGameModeExtension;
import com.autyism.printer.utils.BlockUtils;
import com.autyism.printer.utils.InventoryUtils;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import com.autyism.printer.utils.LitematicaUtils;
import com.autyism.printer.utils.PacketUtils;
import com.autyism.printer.utils.PlayerUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
//? if >=1.21.2
import net.minecraft.world.entity.player.Input;

public class ActionManager {
    public static final ActionManager INSTANCE = new ActionManager();

    public BlockPos target;
    @Nullable
    public BlockPos workPos;
    public Direction side;
    public Vec3 hitModifier;
    public boolean useShift = false;
    public boolean useProtocol = false;
    /** 用 ALE 按投影形状放的铁轨（服务端也装了 ALE 时，见 AleRails）；别的放置为 null */
    @Nullable
    public net.minecraft.world.level.block.state.BlockState exactRail;
    /** 用协议放的方块应该是什么状态（用来核对服务端认不认协议，见 ServerProtocol） */
    @Nullable
    public net.minecraft.world.level.block.state.BlockState protocolWanted;
    @Setter
    @Nullable
    public PlayerLook look;
    public boolean needWaitModifyLook = false;
    /**
     * 服务端判断活塞、侦测器、发射器、贴墙方块等的朝向时用的是“头部朝向”，而头部朝向要等服务端处理这个玩家的
     * 下一个 tick 才跟上视角包。固定等几个 tick 不可靠：网络卡一下时转头包和放置包会一起到达、挤进同一次处理。
     * <p>
     * 可靠的办法：转头之后发一个“停止挖掘一个够不着的格子”的包当标记（服务端什么都不做，只回确认），
     * 收到它的确认再放。服务端回确认之后才会在同一个 tick 里更新头部朝向，而我们之后发的放置包
     * 要等这个 tick 结束才会被处理，所以那时头一定已经转过去了。
     */
    @Nullable
    private Direction serverHeadDir;
    /** 最后一次改变水平朝向的视角包发出时的动作序号：之后发出的动作被确认 = 服务端已经按新朝向 tick 过 */
    private int headRotationSeq = Integer.MIN_VALUE;
    private boolean headMarkerSent;
    private int headWaitStart;
    /** 收不到确认时最多等多久（之后照常放，避免卡住） */
    private static final int HEAD_WAIT_TIMEOUT_TICKS = 5; // 40 tick (~2s) 会让假视角挂很久：卡顿 + 多人里玩家移动被拉回

    private static int tickNow() {
        var p = net.minecraft.client.Minecraft.getInstance().player;
        return p == null ? 0 : p.tickCount;
    }

    private static int currentSequence() {
        return Reference.MINECRAFT.level instanceof PacketUtils.SequenceExtension seq ? seq.litematica_printer3$currentSequence() : 0;
    }

    /** 每个发出去、会改变服务端视角的包（移动包、使用物品包）都会调用（见 MixinConnectionRotationNote） */
    public void noteSentRotation(float yaw) {
        Direction d = Direction.fromYRot(yaw);
        if (d != serverHeadDir) {
            serverHeadDir = d;
            headRotationSeq = currentSequence();
            headMarkerSent = false;
        }
    }

    /** 服务端的头已经确定朝 d 了 */
    private boolean headReady(Direction d) {
        return serverHeadDir == d && Reference.MINECRAFT.level != null
                && ActionConfirm.lastAcked(Reference.MINECRAFT.level) > headRotationSeq;
    }

    /** 发标记包：停止挖掘一个远在触及范围之外的格子（服务端判定“太远”，什么都不做，只回确认） */
    private void sendHeadMarker(LocalPlayer player) {
        BlockPos far = player.blockPosition().offset(512, 0, 0);
        PacketUtils.sendPacket(sequence -> new net.minecraft.network.protocol.game.ServerboundPlayerActionPacket(
                net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, far, Direction.DOWN, sequence));
    }

    private static final boolean DEBUG_LOOK = Boolean.getBoolean("ale.debuglook");
    private boolean actionRequiresWaitModifyLook = false;

    private ActionManager() {
    }

    private LocalPlayer queuedPlayer;
    private int queuedSlot, queuedTick;
    private ItemStack queuedStack = ItemStack.EMPTY;
    private BlockState wanted, before, clickedState;

    public void expectPlacement(BlockState required, BlockState current) {
        wanted = required;
        before = current;
        clickedState = queuedPlayer.level().getBlockState(target);
    }

    private boolean stillValid(LocalPlayer player) {
        if (player != queuedPlayer || queuedSlot != InventoryUtils.getSelectedSlot(player.getInventory())
                || !ItemStack.isSameItemSameComponents(queuedStack, player.getMainHandItem())
                || player.tickCount - queuedTick > 20 || player.tickCount < queuedTick) return false;
        if (wanted == null || workPos == null) return true;
        ClientLevel level = Reference.MINECRAFT.level;
        if (!Configs.Print.ENABLED.getBooleanValue() || !Configs.Core.WORK_SWITCH.getBooleanValue()
                || level == null || !level.hasChunkAt(target) || !level.hasChunkAt(workPos)
                || level.getBlockState(workPos) != before || level.getBlockState(target) != clickedState
                || fi.dy.masa.litematica.world.SchematicWorldHandler.getSchematicWorld() == null
                || LitematicaUtils.getBlockState(workPos) != wanted
                || (player.tickCount != queuedTick && (!LitematicaUtils.isSchematicBlock(workPos)
                || !com.autyism.printer.handler.ModuleManager.PRINT.inPrintSelection(workPos)))
                || InventoryUtils.inventorySwapSettling(player)) return false;
        return !before.canBeReplaced() || !GravityPlacement.applies(wanted)
                || GravityPlacement.valid(level, player, workPos, wanted, player.getMainHandItem(),
                        new BlockHitResult(clickPoint(), side, target, false));
    }

    public void queueClick(@NotNull BlockPos target, @NotNull Direction side, @NotNull Vec3 hitModifier, boolean useShift) {
        queueClick(target, side, hitModifier, useShift, null);
    }

    /**
     * @param workPos 本次操作针对的方块坐标（放置/交互的目标），延迟发送前用于复核渲染层与可达性
     */
    public void queueClick(@NotNull BlockPos target, @NotNull Direction side, @NotNull Vec3 hitModifier, boolean useShift, @Nullable BlockPos workPos) {
        // 旧队列未发送就被新操作覆盖：直接替换。
        // 原实现在此丢弃新操作，但调用方随后仍会写入新的 look/hitModifier 并发送，导致旧坐标配上新朝向 → 放错方块/方向。
        queuedPlayer = Reference.MINECRAFT.player;
        queuedSlot = InventoryUtils.getSelectedSlot(queuedPlayer.getInventory());
        queuedStack = queuedPlayer.getMainHandItem().copy();
        queuedTick = queuedPlayer.tickCount;
        wanted = before = clickedState = null;
        this.target = target.immutable();
        this.workPos = workPos == null ? null : workPos.immutable();
        this.side = side;
        this.hitModifier = hitModifier;
        this.useShift = useShift;
        this.aimAtClick = false;
    }

    public ActionManager sendQueue(LocalPlayer player) {
        if (target != null && !stillValid(player)) {
            clearQueue();
            return this;
        }
        if (aimHoldTick >= 0 && (isMovingHorizontally(player) || (target == null && tickNow() != aimHoldTick))) {
            aimHoldTick = -1;
            look = null;
            fakeLookOutstanding = false;
            markRestore();
        }
        // Quy tắc: khi đang đi, không được để góc giả tồn tại. Server mô phỏng chuyển động theo góc đang giữ;
        // góc giả (yaw khác camera) làm lệch mô phỏng → server kéo người chơi về. Khôi phục góc thật trước, action chờ đứng yên.
        walkingNow = isMovingHorizontally(player);
        if (walkingNow) {
            if (fakeLookOutstanding || aimHoldTick >= 0) restoreRealLookNow(player);
            if (look != null && target != null) {
                needWaitModifyLook = true;
                return this;
            }
        }
        if (target == null || side == null || hitModifier == null) {
            clearQueue();
            return this;
        }
        // 等待转头期间玩家可能已跳跃/移动或切换了渲染层：发送前复核，避免把方块放到未选择的层或够不着的位置
        if (workPos != null && (!LitematicaUtils.isPositionWithinRange(workPos) || !PlayerUtils.canInteracted(workPos))) {
            clearQueue();
            return this;
        }
        // E2E 实测（packets.log）：不限制时一个 tick 能发 20+ 个 ServerboundUseItemOnPacket，服务端判定刷包，踢出客户端。
        // 每 tick 最多发 MAX_USE_PACKETS_PER_TICK 个交互包，超出的动作留在队列里，下一 tick 再发（不丢动作）。
        if (tickNow() == usePacketsTick && usePacketsThisTick >= MAX_USE_PACKETS_PER_TICK) {
            needWaitModifyLook = true;
            return this;
        }
        if (tickNow() != usePacketsTick) {
            usePacketsTick = tickNow();
            usePacketsThisTick = 0;
        }

        // 用协议放一个看头部朝向的方块（侦测器、活塞、发射器……水平朝向），而服务端的头还不朝那边：
        // 放对了只能是服务端按协议放的（原版这时用的是旧的头部朝向），所以这一块能确定服务端认不认协议（见 ServerProtocol）
        boolean protocolProbe = false;
        if (useProtocol && protocolWanted != null && look != null && ServerProtocol.headDependent(protocolWanted.getBlock())) {
            Direction need = BlockUtils.orderedByNearest(look.yaw(), look.pitch())[0];
            protocolProbe = need.getAxis().isHorizontal() && serverHeadDir != need;
        }
        // 瞄准点击点（台阶等）：走路时转视角会让服务端按假视角推算移动，回弹就是这么来的，所以只在站稳时做，走路时等待
        // fix13: góc aim của mỗi lần đặt phải nhắm đúng điểm click của chính lần đó. Trước đây chỉ tính khi look == null,
        // nên góc còn giữ từ lần đặt trước (aimHold) bị dùng lại cho ô khác → gói USE chỉ về ô khác, server từ chối, kéo người chơi về.
        // fix14: block không hướng: nếu tia camera hiện tại đã cắt khối được click và mắt nằm ngoài mặt đặt thì không cần aim.
        // Server đã có đúng yaw/pitch của camera → không đổi góc → không có độ lệch mô phỏng → được đặt khi đang đi.
        boolean cameraCovers = !useProtocol && aimWindowYaw == null && aimAtClick && cameraCoversClick(player);
        if (cameraCovers && look != null) {
            // server đang giữ góc aim của lần trước: trả góc camera trước, chờ 1 tick để gói trả góc tới server
            restoreRealLookNow(player);
            needWaitModifyLook = true;
            return this;
        }
        if (aimAtClick && !cameraCovers) {
            if (isMovingHorizontally(player)) {
                needWaitModifyLook = true;
                return this;
            }
            look = aimLookAt(player, clickPoint());
            if (aimWindowYaw != null) {
                float diff = Math.abs(((look.yaw() - aimWindowYaw) % 360 + 540) % 360 - 180);
                if (diff > 44f) { look = null; needWaitModifyLook = true; return this; }
            }
            aimedThisUse = true;
        }
        if (look != null) {
            // 同一个假视角每刻重发是纯冗余包（服务端头部已经是它），只在变化时发。E2E 复现：每 tick 重复发导致 "You are sending too many packets!" 踢人。
            if (!look.equals(deliveredLook)) {
                // fix11: không gửi gói Rot riêng (mỗi tick chỉ 1 gói di chuyển). Góc aim nằm trên gói di chuyển
                // vanilla cuối tick này (PacketUtils.getFixedPacket); USE đặt ở tick sau, khi server đã có góc.
                if (aimRequestTick < 0) aimRequestTick = tickNow();
                if (tickNow() - aimRequestTick < AIM_DELIVERY_TIMEOUT_TICKS) {
                    needWaitModifyLook = true;
                    return this;
                }
                // dự phòng: server vẫn chưa nhận góc sau nhiều tick
                PacketUtils.sendLookPacket(player, look);
            }
            aimRequestTick = -1;
            lastSentFakeLook = look;
            fakeLookOutstanding = true;
            lastFakeLookTick = tickNow();
        }
        if (DEBUG_LOOK) {
            System.out.println("[printer-look] target=" + target + " protocol=" + useProtocol + " side=" + side + " look=" + look + " needWait=" + needWaitModifyLook
                    + " requiresWait=" + actionRequiresWaitModifyLook + " playerRot=" + player.getYRot() + "/" + player.getXRot()
                    + " clientAt=" + player.level().getBlockState(target) + " clientNext=" + player.level().getBlockState(target.relative(side))
                    + " workPos=" + workPos + " tick=" + player.tickCount);
        }

        if (!useProtocol && actionRequiresWaitModifyLook && look != null) {
            Direction lookDirection = BlockUtils.orderedByNearest(look.yaw(), look.pitch())[0];
            // 水平朝向：等服务端确认头已经转过去（见 serverHeadDir 的说明）；连续放同朝向的方块不用再等
            if (lookDirection.getAxis().isHorizontal() && !headReady(lookDirection)) {
                if (!headMarkerSent) {
                    sendHeadMarker(player); // 在上面的视角包之后发，服务端按顺序处理
                    headMarkerSent = true;
                    headWaitStart = tickNow();
                }
                if (tickNow() - headWaitStart <= HEAD_WAIT_TIMEOUT_TICKS && tickNow() >= headWaitStart) {
                    if (TickTrace.ENABLED) TickTrace.detail("head-wait " + lookDirection + " for " + (tickNow() - headWaitStart) + " ticks at " + target.toShortString());
                    needWaitModifyLook = true;
                    return this;
                }
            }
        }
        needWaitModifyLook = false;

        Vec3 hitVec = clickPoint();
        boolean wasSneak = player.isShiftKeyDown();
        if (useShift && !wasSneak) {
            setShift(player, true);
        } else if (!useShift && wasSneak) {
            setShift(player, false);
        }
        try {
            MultiPlayerGameModeExtension gameModeExtension = (MultiPlayerGameModeExtension) Reference.MINECRAFT.gameMode;
            if (gameModeExtension != null) {
                boolean localPrediction = !Configs.Placement.PRINT_USE_PACKET.getBooleanValue() && !predictionIneffective(player);
                // 放新方块之前这一格的样子：放完客户端还是没变，说明客户端的预测被关掉了（见 predictionIneffective）
                net.minecraft.world.level.block.state.BlockState placeBefore = localPrediction && workPos != null
                        ? player.level().getBlockState(workPos) : null;
                BlockHitResult blockHitResult = new BlockHitResult(hitVec, side, target, false);
                if (DEBUG_LOOK) {
                    System.out.println("[printer-use] target=" + target.toShortString() + " hand=" + player.getMainHandItem().getItem()
                            //? if <1.21.5 {
                            /*+ " slot=" + player.getInventory().selected + " stateId=" + player.inventoryMenu.getStateId()
                            *///?} else
                            + " slot=" + player.getInventory().getSelectedSlot() + " stateId=" + player.inventoryMenu.getStateId()
                            + " tick=" + player.tickCount);
                }
                // 手上的物品和数量（用完最后一个以后手上是空的，所以先记下来）：看客户端这次有没有自己扣掉一个
                net.minecraft.world.item.ItemStack handBefore = player.getMainHandItem();
                net.minecraft.world.item.Item usedItem = handBefore.getItem();
                int countBefore = handBefore.getCount();
                // 手上那一组是同一个对象，放完最后一个以后它自己就成了空的：先记下放之前是不是空手
                boolean hadItem = !handBefore.isEmpty();
                usePacketsThisTick++;
                long sendStart = TickTrace.ENABLED ? System.nanoTime() : 0;
                // fix12: vanilla dự đoán hướng khối (cầu thang, lò, ...) theo yRot của client, còn server lấy từ gói di chuyển
                // (góc aim). Đặt yRot = aim trong đúng lúc đặt để dự đoán khớp server, rồi khôi phục ngay.
                float syncYaw = player.getYRot();
                float syncPitch = player.getXRot();
                if (look != null) {
                    player.setYRot(look.yaw());
                    player.setXRot(look.pitch());
                }
                try {
                    if (exactRail != null && workPos != null) {
                        // 服务端也有 ALE：这节铁轨直接放成投影里的形状（见 AleRails）
                        MultiPlayerGameModeExtension gm = gameModeExtension;
                        com.autyism.printer.compat.AleRails.place(workPos, exactRail,
                                () -> gm.litematica_printer$useItemOn(localPrediction, InteractionHand.MAIN_HAND, blockHitResult));
                    } else {
                        gameModeExtension.litematica_printer$useItemOn(localPrediction, InteractionHand.MAIN_HAND, blockHitResult);
                    }
                } finally {
                    player.setYRot(syncYaw);
                    player.setXRot(syncPitch);
                }
                if (TickTrace.ENABLED) {
                    TickTrace.sendNanos += System.nanoTime() - sendStart;
                    TickTrace.action();
                }
                if (placeBefore != null && placeBefore.canBeReplaced()) {
                    notePrediction(player, player.level().getBlockState(workPos) != placeBefore);
                }
                net.minecraft.world.item.ItemStack handAfter = player.getMainHandItem();
                boolean consumedLocally = hadItem
                        && (handAfter.isEmpty() ? countBefore == 1 : handAfter.is(usedItem) && handAfter.getCount() < countBefore);
                // 记下这次动作的序号：服务端确认之前不再碰这个格子（见 ActionConfirm）
                if (Reference.MINECRAFT.level instanceof com.autyism.printer.utils.PacketUtils.SequenceExtension seq) {
                    ActionConfirm.sent(Reference.MINECRAFT.level, target, side, seq.litematica_printer3$currentSequence(), player.tickCount,
                            usedItem, consumedLocally);
                    // 用协议放的：确认回来后看服务端是不是照着放了（服务端不认协议就改回转头放置）
                    if (useProtocol && workPos != null && protocolWanted != null) {
                        ServerProtocol.sent(workPos, seq.litematica_printer3$currentSequence(), player.tickCount, protocolWanted, protocolProbe);
                    }
                }
            }
        } finally {
            if (useShift != wasSneak) setShift(player, wasSneak);
        }
        boolean holdAim = aimedThisUse;
        PlayerLook heldLook = look;
        aimedThisUse = false;
        finishQueue();
        if (holdAim) {
            look = heldLook;
            aimHoldTick = tickNow();
            fakeLookOutstanding = true;
            lastFakeLookTick = tickNow();
        }
        sentCount++;
        return this;
    }

    /** 发出过多少个动作（每发一个客户端世界都可能变了；Print 读方块状态的缓存靠它作废） */
    public int sentCount;

    // ---------------- 客户端预测没用时直接发放置包 ----------------
    /**
     * 原版放方块时客户端先自己模拟一遍（各个模组的放置钩子都会跑一遍），这一步占了打印机放一块的大约一半时间。
     * 有的模组把这一步的结果关掉了（例如 Meteor 的 NoGhostBlocks：客户端不先显示方块，等服务端回来）：模拟白跑，
     * 只是费时间。连续好几块新方块放下去客户端都没变，就当作预测被关掉了，这个世界里之后直接发放置包
     * （和“用封包放置”一样），每 tick 能放的方块多一半左右。客户端有一次显示出了刚放的方块，就从头数
     */
    private static final int NO_EFFECT_STREAK = 8;
    private int predictionNoEffect;
    private boolean predictionOff;
    @Nullable
    private net.minecraft.world.level.Level predictionLevel;

    private boolean predictionIneffective(LocalPlayer player) {
        if (player.level() != predictionLevel) {
            predictionLevel = player.level();
            predictionNoEffect = 0;
            predictionOff = false;
        }
        return predictionOff;
    }

    private void notePrediction(LocalPlayer player, boolean shown) {
        if (shown) {
            predictionNoEffect = 0;
            return;
        }
        if (++predictionNoEffect >= NO_EFFECT_STREAK && !predictionOff) {
            predictionOff = true;
            if (TickTrace.ENABLED) TickTrace.detail("prediction off: placing with packets");
        }
    }

    public void setNeedWaitModifyLookFromAction(boolean needWaitModifyLook) {
        this.actionRequiresWaitModifyLook = needWaitModifyLook;
    }

    public void setShift(LocalPlayer player, boolean shift) {
        //? if <1.21.6 {
        /*// 1.21.5 的服务端只按 PRESS_SHIFT_KEY / RELEASE_SHIFT_KEY 改潜行状态（输入包里的 shift 不影响潜行）
        net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket packet = new net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket(player,
                shift ? net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket.Action.PRESS_SHIFT_KEY
                        : net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket.Action.RELEASE_SHIFT_KEY);
        *///?} else {
        Input input = new Input(player.input.keyPresses.forward(), player.input.keyPresses.backward(), player.input.keyPresses.left(), player.input.keyPresses.right(), player.input.keyPresses.jump(), shift, player.input.keyPresses.sprint());
        ServerboundPlayerInputPacket packet = new ServerboundPlayerInputPacket(input);
        //?}
        player.setShiftKeyDown(shift);
        PacketUtils.sendPacket(packet);
    }

    /**
     * 队列作废时（够不着了、被快捷键 / 容器打断）把服务端的视角改回玩家真实视角。以前只是把 look 清掉就不管了：
     * 服务端最后收到的还是打印机的假视角（可能一直抬着头/低着头），之后玩家不转鼠标就不会再发视角包，
     * 服务端（和其他玩家看到的头）就一直停在假视角上；有的服务器还会按这个视角做位置纠正，把相机猛地拉回去。
     * 正常放完不走这里（见 finishQueue）：同一朝向的下一块要沿用服务端已经转好的头，不能又等一轮。
     */
    private void restoreRealLook() {
        PlayerLook fake = this.look;
        if (fake == null) return;
        LocalPlayer player = net.minecraft.client.Minecraft.getInstance().player;
        if (player == null || player.connection == null) return;
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        if (Direction.fromYRot(yaw) == Direction.fromYRot(fake.yaw()) && Math.abs(pitch - fake.pitch()) < 0.01F) {
            return;
        }
        // 先清掉 look：sendLookPacket 也会经过 getFixedPacket，否则又会被换回假视角
        this.look = null;
        this.fakeLookOutstanding = false;
        markRestore();
    }

    /** 打印停下后服务端还挂着假视角（finishQueue 不恢复，方便同朝向的下一块）：空闲一段时间就换回玩家真实视角 */
    private static final int IDLE_RESTORE_TICKS = 10;
    private boolean fakeLookOutstanding;
    private static final int MAX_USE_PACKETS_PER_TICK = 2;
    private int usePacketsTick = -1;
    private int usePacketsThisTick;
    private PlayerLook lastSentFakeLook;
    /** fix11: góc giả thực sự đã nằm trên gói di chuyển gửi đi (server đang giữ góc này) */
    private PlayerLook deliveredLook;
    /** fix11: cần trả góc thật; gói di chuyển kế tiếp mang góc camera thật (không gửi gói Rot riêng) */
    public boolean restorePending;
    private int aimRequestTick = -1;
    /** fix11: chờ góc aim tới server tối đa bấy nhiêu tick trước khi dự phòng gửi Rot riêng */
    private static final int AIM_DELIVERY_TIMEOUT_TICKS = 2;
    /** Print 设置：本次动作是否需要把视角临时转到点击点（见 Action.setAimAtClick） */
    public boolean aimAtClick;
    /** Stairs: cửa sổ yaw cho phép (null = không ràng buộc) */
    public Float aimWindowYaw;
    /** Người chơi đang đi (theo vận tốc ngang): PacketUtils không được viết lại gói di chuyển thành góc giả */
    public boolean walkingNow;
    /** Góc giả được giữ qua gói flying của tick đặt; -1 = không giữ */
    private int aimHoldTick = -1;
    /** 本次 sendQueue 是否临时换了视角：发出后要立刻换回真实视角 */
    private boolean aimedThisUse;
    private int lastFakeLookTick;

    /** 点击点：原版 BlockHitResult 用的那一个点（门轴、台阶半高都由它决定，瞄准和放置必须一致） */
    /**
     * fix14: tia từ mắt theo góc camera hiện tại (góc server đang có khi không có góc giả) có cắt khối được click
     * trong tầm tương tác, và mắt nằm phía ngoài mặt đặt (cùng điều kiện RotationPlace / PositionPlace của Grim).
     */
    private boolean cameraCoversClick(LocalPlayer player) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        Vec3 end = eye.add(dir.scale(player.blockInteractionRange()));
        if (new net.minecraft.world.phys.AABB(target).clip(eye, end).isEmpty()) return false;
        Vec3 normal = Vec3.atLowerCornerOf(BlockUtils.getVector(side));
        Vec3 facePoint = Vec3.atCenterOf(target).add(normal.scale(0.5));
        return eye.subtract(facePoint).dot(normal) > 0;
    }

    private Vec3 clickPoint() {
        if (useProtocol) return hitModifier;
        Vec3 targetCenter = Vec3.atCenterOf(target);
        Vec3 sideOffset = Vec3.atLowerCornerOf(BlockUtils.getVector(side)).scale(0.5);
        // hitModifier 是世界坐标系下的偏移（只有门的门轴用到了水平分量，其余都是竖直分量）。
        // 原来这里按 (朝向角度+90) 去 yRot，但 yRot 的参数是弧度，结果是一个毫无意义的随机旋转，门轴因此会放反
        Vec3 rotatedHitModifier = hitModifier.scale(0.5);
        return targetCenter.add(sideOffset).add(rotatedHitModifier);
    }

    /** fix15: gọi từ PacketUtils khi gói di chuyển sắp gửi đi lúc đang đi: trả góc camera ngay trên gói này */
    public void forceRealLook(LocalPlayer player) {
        restoreRealLookNow(player);
    }

    private void restoreRealLookNow(LocalPlayer player) {
        aimHoldTick = -1;
        look = null;
        fakeLookOutstanding = false;
        markRestore();
    }

    private static boolean isMovingHorizontally(LocalPlayer player) {
        Vec3 v = player.getDeltaMovement();
        return v.x * v.x + v.z * v.z > 1.0E-4;
    }

    /** 从眼睛看向 point 需要的 yaw/pitch（Minecraft 约定：yaw=0 朝南，x=-sin(yaw)cos(pitch)，z=cos(yaw)cos(pitch)，y=-sin(pitch)） */
    private static PlayerLook aimLookAt(LocalPlayer player, Vec3 point) {
        Vec3 eye = player.getEyePosition();
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        return new PlayerLook(yaw, pitch);
    }

    public void restoreIfIdle(LocalPlayer player) {
        if (!fakeLookOutstanding || target != null || look != null) return;
        if (tickNow() - lastFakeLookTick < IDLE_RESTORE_TICKS) return;
        fakeLookOutstanding = false;
        markRestore();
    }

    /** fix11: server đã nhận góc aim (gói di chuyển vanilla được viết lại) */
    public void noteAimSent(PlayerLook sent) {
        this.deliveredLook = sent;
    }

    /** fix11: gói di chuyển đã mang góc camera thật */
    public void consumeRestore() {
        this.restorePending = false;
    }

    /** fix11: trả góc thật qua gói di chuyển kế tiếp, không gửi gói Rot riêng */
    private void markRestore() {
        this.restorePending = true;
        this.deliveredLook = null;
        this.lastSentFakeLook = null;
        this.aimRequestTick = -1;
    }

    public void releaseWorld() {
        resetQueue();
        predictionLevel = null;
        serverHeadDir = null;
        headMarkerSent = restorePending = fakeLookOutstanding = false;
        aimHoldTick = aimRequestTick = usePacketsTick = -1;
        deliveredLook = lastSentFakeLook = null;
    }

    public void clearQueue() {
        restoreRealLook();
        resetQueue();
    }

    /** 动作已经发出去了：不要再发真实视角把服务端的头改回来，否则同一朝向的下一块又要重新等一轮转头确认 */
    private void finishQueue() {
        resetQueue();
    }

    private void resetQueue() {
        queuedPlayer = null;
        queuedStack = ItemStack.EMPTY;
        wanted = before = clickedState = null;
        aimedThisUse = false;
        aimWindowYaw = null;
        this.target = null;
        this.workPos = null;
        this.side = null;
        this.hitModifier = null;
        this.useShift = false;
        this.useProtocol = false;
        this.protocolWanted = null;
        this.exactRail = null;
        this.needWaitModifyLook = false;
        this.actionRequiresWaitModifyLook = false;
        this.look = null;
    }
}