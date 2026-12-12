package com.autyism.printer.printer;

import com.autyism.printer.printer.action.Action;
import com.autyism.printer.utils.BlockUtils;
import com.autyism.printer.utils.PlayerUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/** Gravity, the clicked surface and the resulting state are independent constraints. */
public final class GravityPlacement {
    private GravityPlacement() {}

    public static boolean applies(BlockState wanted) {
        return wanted.getBlock() instanceof FallingBlock || wanted.getBlock() instanceof BrushableBlock;
    }

    public static boolean supported(ClientLevel level, BlockPos pos, int tick) {
        BlockPos below = pos.below();
        return level.hasChunkAt(below) && !FallingBlock.isFree(level.getBlockState(below))
                && !ActionConfirm.pending(level, below, tick);
    }

    public static boolean valid(ClientLevel level, LocalPlayer player, BlockPos pos, BlockState wanted,
                                ItemStack stack, BlockHitResult hit) {
        if (!supported(level, pos, player.tickCount) || !level.hasChunkAt(hit.getBlockPos())
                || !stack.is(wanted.getBlock().asItem())) return false;
        if (player.getEyePosition().distanceTo(hit.getLocation()) > PlayerUtils.interactionLimit(player)) return false;
        BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit) {
            @Override
            public Direction getHorizontalDirection() {
                return wanted.getBlock() instanceof AnvilBlock
                        ? wanted.getValue(AnvilBlock.FACING).getCounterClockWise() : super.getHorizontalDirection();
            }
        };
        if (!context.getClickedPos().equals(pos) || !context.canPlace()) return false;
        BlockState result = wanted.getBlock().getStateForPlacement(context);
        return result == wanted && result.canSurvive(level, pos)
                && level.isUnobstructed(result, pos, net.minecraft.world.phys.shapes.CollisionContext.of(player));
    }

    /** Try the actual outline, including interior faces of slabs and narrow posts. */
    @Nullable
    public static Direction choose(ClientLevel level, LocalPlayer player, BlockPos pos, BlockState wanted, Action action) {
        Vec3 eye = player.getEyePosition();
        ItemStack stack = new ItemStack(wanted.getBlock());
        for (Direction side : action.getSides().keySet()) {
            BlockPos clicked = pos.relative(side);
            if (!level.hasChunkAt(clicked) || ActionConfirm.pending(level, clicked, player.tickCount)) continue;
            BlockState state = level.getBlockState(clicked);
            if (state.canBeReplaced()) continue;
            var shape = state.getShape(level, clicked);
            Direction face = side.getOpposite();
            Vec3 normal = Vec3.atLowerCornerOf(BlockUtils.getVector(face));
            for (var part : shape.toAabbs()) {
                double extent = face.getAxis().choose(part.getXsize(), part.getYsize(), part.getZsize());
                Vec3 point = part.getCenter().add(Vec3.atLowerCornerOf(clicked)).add(normal.scale(extent * .5));
                if (eye.subtract(point).dot(normal) <= 0 || eye.distanceTo(point) > PlayerUtils.interactionLimit(player)) continue;
                var hit = shape.clip(eye, point.subtract(normal.scale(.001)), clicked);
                if (hit == null || hit.getDirection() != face || !valid(level, player, pos, wanted, stack, hit)) continue;
                Vec3 offset = hit.getLocation().subtract(Vec3.atCenterOf(clicked)).scale(2).subtract(normal);
                action.setRequiresSupport().setSides(Map.of(side, offset));
                return side;
            }
        }
        return null;
    }
}
