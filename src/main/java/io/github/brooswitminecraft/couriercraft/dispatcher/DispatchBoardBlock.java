package io.github.brooswitminecraft.couriercraft.dispatcher;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;


/**
 * MINECRAFT-323: the existing {@link DispatcherBlocks#DISPATCH_BOARD} gains dispatcher
 * interaction. Right-clicking it opens the same offers menu, through the same
 * {@link DispatcherOfferService} the Dispatcher villager interaction ({@link DispatcherInteractionHandler})
 * uses, as a fixed level-one ({@link #FIXED_LEVEL}) dispatch source — the board itself never
 * progresses levels the way a villager does. Each placed board gets its own persisted
 * {@link DispatchBoardBlockEntity#getOrCreateBoardId() UUID}, which together with the current
 * Minecraft day seeds that board's deterministic daily jobs (MINECRAFT-321's model), exactly as
 * a Dispatcher villager's own UUID does for its jobs.
 *
 * <p>Still the Dispatcher's job-site {@code PoiType} block (MINECRAFT-196) — adding
 * {@link EntityBlock}/right-click behavior here does not add any new {@link BlockState}
 * properties, so {@link DispatcherPoiTypes#DISPATCH_BOARD}'s existing state-set registration is
 * unaffected.
 */
public final class DispatchBoardBlock extends Block implements EntityBlock {

    /** "Fixed level-one dispatch source": never a villager's own progressing profession level. */
    public static final int FIXED_LEVEL = 1;

    public DispatchBoardBlock(Properties properties) {
        super(properties);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new DispatchBoardBlockEntity(pos, state);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (!(level instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }
        if (!(level.getBlockEntity(pos) instanceof DispatchBoardBlockEntity boardEntity)) {
            return InteractionResult.PASS;
        }

        UUID boardId=boardEntity.getOrCreateBoardId();
        if(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(serverPlayer,boardId,pos))return InteractionResult.CONSUME;
        boolean active=DeliveryContracts.hasActive(serverPlayer);
        if(active)serverPlayer.sendSystemMessage(Component.translatable("message.dynamicvehicles.dispatcher.already_active"));
        var role=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().roles().get("dynamiccontracts:dispatcher");
        if(role==null)return InteractionResult.CONSUME;
        var origin=new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Origin(boardId,pos,role.profession());
        var offers=active?java.util.List.<io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer>of():io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.generate(serverPlayer,serverLevel,origin,role);
        DispatcherMenuAnchor anchor=openingPlayer->openingPlayer.level()==serverLevel&&serverLevel.getBlockEntity(pos)==boardEntity&&openingPlayer.distanceToSqr(Vec3.atCenterOf(pos))<=64;
        io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.open(serverPlayer,offers,anchor,role);

        return InteractionResult.CONSUME;
    }
}
