package com.autyism.printer.utils;

import com.autyism.printer.mixin.printer.mc.ServerboundMovePlayerPacketAccessor;
import com.autyism.printer.mixin.extension.MultiPlayerGameModeExtension;
import com.autyism.printer.printer.ActionManager;
import com.autyism.printer.printer.PlayerLook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.phys.Vec3;

public class PacketUtils {

    private static final Minecraft client = Minecraft.getInstance();

    public static void sendPacket(Packet<?> packet) {
        ClientPacketListener connection = client.getConnection();
        if (connection != null) {
            connection.send(packet);
        }
    }

    public static void sendPacket(MultiPlayerGameModeExtension.PredictiveAction packetCreator) {
        if (client.level instanceof SequenceExtension sequenceExtension) {
            int currentSequence = sequenceExtension.litematica_printer3$getSequence();
            Packet<ServerGamePacketListener> packet = packetCreator.predict(currentSequence);
            PacketUtils.sendPacket(packet);
        }
    }

    public static void sendLookPacket(LocalPlayer playerEntity, float lookYaw, float lookPitch) {
        playerEntity.connection.send(new ServerboundMovePlayerPacket.Rot(
                lookYaw,
                lookPitch,
                playerEntity.onGround()
                //? if >=1.21.2
                , playerEntity.horizontalCollision
        ));
    }

    public static void sendLookPacket(LocalPlayer playerEntity, PlayerLook playerLook) {
        sendLookPacket(playerEntity, playerLook.yaw(), playerLook.pitch());
    }


    public static boolean isRotPacket(Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket.Rot;
    }

    public static boolean isMovePlayerPacket(Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket;
    }

    public static Packet<?> getFixedPacket(Packet<?> packet) {
        // 服务端最后收到的视角在 MixinConnectionRotationNote 里记（所有真正发出去的包，包括使用物品包）
        return getFixedPacket0(packet);
    }

    private static Packet<?> getFixedPacket0(Packet<?> packet) {
        // fix15: vận tốc tại đúng thời điểm gửi gói (cuối tick) quyết định đang đi hay không. Nếu đang đi mà còn góc aim
        // trên gói thì server dự đoán bước đi theo góc sai → kéo về. Trả góc camera ngay trên chính gói này.
        if (client.player != null && ActionManager.INSTANCE.look != null) {
            Vec3 v = client.player.getDeltaMovement();
            if (v.x * v.x + v.z * v.z > 1.0E-4) ActionManager.INSTANCE.forceRealLook(client.player);
        }
        if (ActionManager.INSTANCE.restorePending) {
            Packet<?> real = restoreRealPacket(packet);
            if (real != null) return real;
        }
        PlayerLook playerLook = ActionManager.INSTANCE.look;
        // đang đi: không viết lại gói di chuyển thành góc giả (xem ActionManager.sendQueue)
        if (playerLook == null || ActionManager.INSTANCE.walkingNow || !(packet instanceof ServerboundMovePlayerPacket move)) {
            return packet;
        }
        ActionManager.INSTANCE.noteAimSent(playerLook);
        boolean onGround = ((ServerboundMovePlayerPacketAccessor) packet).getOnGround();
        if (move instanceof ServerboundMovePlayerPacket.Rot) {
            return new ServerboundMovePlayerPacket.Rot(playerLook.yaw(), playerLook.pitch(), onGround
                    //? if >=1.21.2
                    , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
            );
        }
        // 只有真正带视角的包才需要换成假视角。Pos / StatusOnly 不带视角，服务端的头不会因为它们改变；
        // 把它们改造成 PosRot 反而会：StatusOnly 没有坐标（构造时是 0,0,0）→ 变成“传送到原点”，
        // Pos 每 tick 都带上打印机的假视角（包括抬头/低头）→ 走路、下落时被服务端拉回/纠正，
        // 看起来就是相机上下猛跳、人动不了、跳下去像卡住一样慢慢掉。所以只改 Rot / PosRot。
        // fix11: StatusOnly không có toạ độ -> đổi thành Rot (chỉ mang góc), vẫn đúng 1 gói di chuyển mỗi tick
        if (move instanceof ServerboundMovePlayerPacket.StatusOnly) {
            return new ServerboundMovePlayerPacket.Rot(playerLook.yaw(), playerLook.pitch(), onGround
                    //? if >=1.21.2
                    , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
            );
        }
        // fix11: Pos giữ nguyên toạ độ và được nâng thành PosRot mang góc aim (xem khối bên dưới)
        double x = ((ServerboundMovePlayerPacketAccessor) packet).getX();
        double y = ((ServerboundMovePlayerPacketAccessor) packet).getY();
        double z = ((ServerboundMovePlayerPacketAccessor) packet).getZ();
        return new ServerboundMovePlayerPacket.PosRot(x, y, z, playerLook.yaw(), playerLook.pitch(), onGround
                //? if >=1.21.2
                , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
        );
    }

    /**
     * fix11: khi restorePending, gói di chuyển kế tiếp mang góc camera thật. Rot/PosRot của vanilla đã có góc thật;
     * Pos và StatusOnly được nâng thành PosRot/Rot với góc thật. Không gửi gói riêng, nên mỗi tick vẫn chỉ 1 gói.
     */
    private static Packet<?> restoreRealPacket(Packet<?> packet) {
        if (!(packet instanceof ServerboundMovePlayerPacket move)) return null;
        ActionManager.INSTANCE.consumeRestore();
        if (move instanceof ServerboundMovePlayerPacket.Rot || move instanceof ServerboundMovePlayerPacket.PosRot) {
            return packet;
        }
        LocalPlayer player = client.player;
        if (player == null) return packet;
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        boolean onGround = ((ServerboundMovePlayerPacketAccessor) packet).getOnGround();
        if (move instanceof ServerboundMovePlayerPacket.StatusOnly) {
            return new ServerboundMovePlayerPacket.Rot(yaw, pitch, onGround
                    //? if >=1.21.2
                    , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
            );
        }
        return new ServerboundMovePlayerPacket.PosRot(
                ((ServerboundMovePlayerPacketAccessor) packet).getX(),
                ((ServerboundMovePlayerPacketAccessor) packet).getY(),
                ((ServerboundMovePlayerPacketAccessor) packet).getZ(),
                yaw, pitch, onGround
                //? if >=1.21.2
                , ((ServerboundMovePlayerPacketAccessor) packet).getHorizontalCollision()
        );
    }

    public interface SequenceExtension {
        /** 申请一个新的动作序号（发包模式用） */
        default int litematica_printer3$getSequence() {
            return 0;
        }

        /** 最近一次动作用的序号（不申请新的） */
        default int litematica_printer3$currentSequence() {
            return 0;
        }
    }
}