package com.autyism.printer.printer.action;

import lombok.Getter;
import com.autyism.printer.config.Configs;
import com.autyism.printer.interfaces.Implementation;
import com.autyism.printer.printer.ActionManager;
import com.autyism.printer.printer.PlayerLook;
import com.autyism.printer.utils.BlockUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

public class Action {
    protected Map<Direction, Vec3> sides;

    @Nullable
    @Getter
    protected PlayerLook playerLook = null;
    /** 朝向不影响方块状态、只由点击位置决定结果（台阶半高 / 面）：发放置前把视角临时转到点击点上，Grim 的 RotationPlace 才会放行 */
    protected boolean aimAtClick = false;

    @Nullable
    protected Item[] clickItems; // null == 空手
    protected boolean requiresSupport = false;

    @Getter
    @Nullable
    protected Boolean shift = null;

    @Getter
    protected Boolean needWaitModifyLook = false;

    public Action() {
        this.sides = new java.util.EnumMap<>(Direction.class);
        for (Direction direction : Direction.values()) {
            sides.put(direction, new Vec3(0, 0, 0));
        }
    }

    public Action setLookRotation(int lookRotation) {
        this.playerLook = new PlayerLook(lookRotation);
        return this;
    }

    /** Cửa sổ yaw của facing (stairs): vanilla lấy hướng cardinal GẦN NHẤT, nên yaw trong ±44° quanh đây vẫn cho đúng facing */
    protected Float aimWindowYaw = null;

    /** Stairs: không ép yaw cardinal; chọn mặt đỡ + góc nhìn trúng điểm click, miễn yaw vẫn trong cửa sổ facing */
    public Action setAimWindow(Direction facing) {
        this.aimAtClick = true;
        this.aimWindowYaw = new PlayerLook(facing).yaw();
        return this;
    }

    public Float getAimWindowYaw() {
        return aimWindowYaw;
    }

    public boolean isAimWindow() {
        return aimWindowYaw != null;
    }

    /**
     * Mặt đỡ mà từ vị trí mắt hiện tại Grim (RotationPlace / PositionPlace / FarPlace) chấp nhận:
     * mắt nằm phía ngoài mặt được click, điểm click trong tầm, và góc nhìn để trúng điểm đó còn trong cửa sổ facing.
     * Chọn mặt có độ lệch yaw nhỏ nhất (đệm an toàn). null = từ chỗ đứng này không đặt được, Print sẽ hoãn lớp đó.
     */
    /** fix16: tia camera hiện tại có cắt mặt `face` của khối `clicked` và mắt nằm phía ngoài mặt đó không (cùng điều kiện ActionManager.cameraCoversClick) */
    private static boolean cameraCoversFace(LocalPlayer player, BlockPos clicked, Direction face) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        Vec3 end = eye.add(dir.scale(player.blockInteractionRange()));
        if (new net.minecraft.world.phys.AABB(clicked).clip(eye, end).isEmpty()) return false;
        Vec3 normal = Vec3.atLowerCornerOf(BlockUtils.getVector(face));
        Vec3 facePoint = Vec3.atCenterOf(clicked).add(normal.scale(0.5));
        return eye.subtract(facePoint).dot(normal) > 0;
    }

    public @Nullable Direction getFeasibleSide(ClientLevel world, BlockPos pos, LocalPlayer player) {
        Vec3 eye = player.getEyePosition();
        Direction best = null;
        float bestDiff = Float.MAX_VALUE;
        // fix16: block thường: mặt đầu tiên khả thi theo thứ tự cố định có thể nằm ngoài tầm nhìn (phải quay camera
        // → aim → đứng yên mới đặt). Ưu tiên mặt mà camera đã cắt; không có thì mới rơi về mặt đầu tiên khả thi.
        Direction fallback = null;
        for (Map.Entry<Direction, Vec3> e : getSides().entrySet()) {
            Direction side = e.getKey();
            BlockPos clicked = pos.relative(side);
            BlockState state = world.getBlockState(clicked);
            if (!(BlockUtils.canBeClicked(world, clicked) && !BlockUtils.isReplaceable(state))) continue;
            Direction face = side.getOpposite();
            Vec3 faceN = Vec3.atLowerCornerOf(BlockUtils.getVector(face));
            // Điểm click: đúng công thức ActionManager.clickPoint()
            Vec3 point = Vec3.atCenterOf(clicked).add(faceN.scale(0.5)).add(e.getValue().scale(0.5));
            // PositionPlace: mắt phải nằm phía ngoài mặt được click
            if (eye.subtract(Vec3.atCenterOf(clicked)).dot(faceN) <= 0.5) continue;
            double reach = com.autyism.printer.utils.PlayerUtils.interactionLimit(player);
            if (!net.minecraft.client.Minecraft.getInstance().hasSingleplayerServer()) reach = Math.min(reach, 4.5);
            if (eye.distanceTo(point) > reach) continue;
            if (aimWindowYaw != null) {
                double dx = point.x - eye.x, dz = point.z - eye.z;
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                float diff = Math.abs(((yaw - aimWindowYaw) % 360 + 540) % 360 - 180);
                if (diff > 44f) continue;
                if (diff < bestDiff) { bestDiff = diff; best = side; }
            } else {
                if (cameraCoversFace(player, clicked, face)) return side;
                if (fallback == null) fallback = side;
            }
        }
        return aimWindowYaw != null ? best : fallback;
    }

    public Action setAimAtClick() {
        this.aimAtClick = true;
        return this;
    }

    public boolean isAimAtClick() {
        return aimAtClick;
    }

    public Action setLookDirection(Direction lookDirection) {
        this.playerLook = new PlayerLook(lookDirection);
        return this;
    }

    public Action setLookDirection(Direction lookDirectionYaw, Direction lookDirectionPitch) {
        this.playerLook = new PlayerLook(lookDirectionYaw, lookDirectionPitch);
        return this;
    }

    public Action setNeedWaitModifyLook(boolean needWaitModifyLook) {
        this.needWaitModifyLook = needWaitModifyLook;
        return this;
    }

    public Action setNeedWaitModifyLook() {
        return this.setNeedWaitModifyLook(true);
    }

    public @Nullable Item[] getRequiredItems(Block backup) {
        return clickItems == null ? new Item[]{backup.asItem()} : clickItems;
    }

    public @NotNull Map<Direction, Vec3> getSides() {
        if (this.sides == null) {
            this.sides = new java.util.EnumMap<>(Direction.class);
            for (Direction d : Direction.values()) {
                this.sides.put(d, new Vec3(0, 0, 0));
            }
        }
        return this.sides;
    }

    public Action setSides(Direction.Axis... axis) {
        Map<Direction, Vec3> sides = new java.util.EnumMap<>(Direction.class);
        for (Direction.Axis a : axis) {
            for (Direction d : Direction.values()) {
                if (d.getAxis() == a) {
                    sides.put(d, new Vec3(0, 0, 0));
                }
            }
        }
        this.sides = sides;
        return this;
    }

    public Action setSides(Map<Direction, Vec3> sides) {
        // 固定顺序（EnumMap）：HashMap 的迭代顺序取决于对象哈希，每次启动都可能不同，
        // 会让“点哪个面”在开发环境和真实环境里不一样（门轴、台阶、箱子都因此出过错）
        this.sides = sides.isEmpty() ? new java.util.EnumMap<>(Direction.class) : new java.util.EnumMap<>(sides);
        return this;
    }

    public Action setSides(Direction... directions) {
        Map<Direction, Vec3> sides = new java.util.EnumMap<>(Direction.class);
        for (Direction d : directions) {
            sides.put(d, new Vec3(0, 0, 0));
        }
        this.sides = sides;
        return this;
    }

    @SuppressWarnings("SequencedCollectionMethodCanBeUsed")
    public @Nullable Direction getValidSide(ClientLevel world, BlockPos pos) {
        Map<Direction, Vec3> sides = getSides();
        List<Direction> validSides = new ArrayList<>();
        for (Direction side : sides.keySet()) {
            BlockPos neighborPos = pos.relative(side);
            BlockState neighborState = world.getBlockState(neighborPos);
            if (Configs.Print.PLACE_IN_AIR.getBooleanValue() && !this.requiresSupport
                // TODO: 没理解, 都凭空放置了, 还检查相邻方块类型？所以注释掉了
                // && !Implementation.isInteractive(neighborState.getBlock())
            ) {
                return side;
            }
            if (BlockUtils.canBeClicked(world, neighborPos) && !BlockUtils.isReplaceable(neighborState)) {
                validSides.add(side);
            }
        }
        if (validSides.isEmpty()) {
            return null;
        }
        // 选择一个不需要潜行放置的面
        for (Direction validSide : validSides) {
            BlockState requiredState = world.getBlockState(pos);
            BlockState sideBlockState = world.getBlockState(pos.relative(validSide));
            if (!Implementation.isInteractive(sideBlockState.getBlock()) && requiredState.canSurvive(world, pos)) {
                return validSide;
            }
        }
        return validSides.get(0);
    }

    public Action setItem(Item item) {
        return this.setItems(item);
    }

    public Action setItems(Item... items) {
        this.clickItems = items;
        return this;
    }

    public Action setRequiresSupport(boolean requiresSupport) {
        this.requiresSupport = requiresSupport;
        return this;
    }

    public Action setRequiresSupport() {
        return this.setRequiresSupport(true);
    }

    public Action setShift(boolean useShift) {
        this.shift = useShift;
        return this;
    }

    public Action setShift() {
        return this.setShift(true);
    }

    public Action queueAction(@NotNull BlockPos blockPos, @NotNull Direction side, boolean useShift, @NotNull LocalPlayer player) {
        if (Configs.Print.PLACE_IN_AIR.getBooleanValue() && !this.requiresSupport) {
            ActionManager.INSTANCE.queueClick(
                    blockPos,
                    side.getOpposite(),
                    getSides().get(side),
                    useShift,
                    blockPos
            );
        } else {
            ActionManager.INSTANCE.queueClick(
                    blockPos.relative(side),
                    side.getOpposite(),
                    getSides().get(side),
                    useShift,
                    blockPos
            );
        }
        return this;
    }
}
