package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.stream.Stream;

/**
 * Arrival-side destination founder. When a delivery arrives and no village exists at the
 * destination, the destination is marked with a single Dispatch Board and a single Dispatcher
 * villager placed on the surface, found but never forced: no terrain is cleared or filled, and
 * no shack, platform, or extra villagers are generated (MINECRAFT-393). The top of water counts
 * as a surface, and so does the top of a partial block such as a snow drift or a sloped layer.
 * Grass and flowers give way to the board, as they do for a player placing one. The only reasons to
 * defer are an unloaded destination chunk, a column with nothing to stand on at all, or a column
 * whose candidate board cell or villager clearance is actually blocked (e.g. a low tree canopy); all
 * three leave the delivery active so a later sweep can retry without losing its contract, and none
 * of them mutate the world first.
 */
public final class SettlementFounder {
    /** Partial blocks stacked on natural ground before the column counts as blocked. */
    private static final int MAX_PARTIAL_BLOCKS = 4;

    private SettlementFounder() {
    }

    /** A supply expedition also recognizes existing player-built posts and occupied village POIs. */
    public static boolean existingPostOrVillage(ServerLevel level,BlockPos target){
        if(!level.hasChunkAt(target))return false;
        return level.isVillage(target)||level.structureManager().getStructureWithPieceAt(target,StructureTags.VILLAGE).isValid()||
            boards(level,target).findAny().isPresent();
    }
    /** Dispatch Boards up to 32 blocks away from this column. At any height: a target's own height is only where its job came from. */
    private static Stream<BlockPos> boards(ServerLevel level,BlockPos target){
        return level.getPoiManager().getInSquare(h->h.value()==DispatcherPoiTypes.DISPATCH_BOARD.get(),target,32,PoiManager.Occupancy.ANY)
            .map(PoiRecord::getPos).filter(level::hasChunkAt);
    }
    public static boolean onSupplyArrival(ServerPlayer player,DeliveryContract contract,DeliveryContractStorage storage){
        if(!(player.level() instanceof ServerLevel level))return false;
        BlockPos target=BlockPos.containing((double)contract.destinationStartX(),(double)contract.destinationStartY(),(double)contract.destinationStartZ());
        if(existingPostOrVillage(level,target))return true;
        return onArrival(player,contract,storage);
    }

    /**
     * @return whether arrival can complete. An unloaded destination chunk, or a destination
     *         column with no usable surface, leaves the delivery active so a later sweep can
     *         retry without losing its contract.
     */
    public static boolean onArrival(ServerPlayer player, DeliveryContract contract, DeliveryContractStorage storage) {
        if (!(player.level() instanceof ServerLevel level)) {
            return false;
        }

        BlockPos target = BlockPos.containing((double) contract.destinationStartX(), (double) contract.destinationStartY(),
                (double) contract.destinationStartZ());
        if (!level.hasChunkAt(target)) {
            return false;
        }
        boolean existingVillage = level.structureManager().getStructureWithPieceAt(target, StructureTags.VILLAGE).isValid()
                || boards(level, target).anyMatch(board -> VillageSitePost.isPost(level, board));
        String key = settlementKey(contract);

        SettlementFoundationPlan.Decision decision = SettlementFoundationPlan.decide(existingVillage, storage.hasFoundedSettlement(key));
        if (decision != SettlementFoundationPlan.Decision.FOUND) {
            return true;
        }

        BlockPos boardPos = findSurfacePoint(level, target);
        if (boardPos == null) {
            // No usable surface at this column - nothing to stand on, no room within the build
            // height limit, or the candidate board/villager cells are actually occupied (e.g. a
            // low canopy). A single, bounded check, not a scan or retry loop, and no destructive
            // placement is attempted. The contract stays active so a later sweep retries, exactly
            // like the unloaded-chunk case above.
            return false;
        }

        // Persist the one-way claim before mutating the world. Repeated arrival,
        // reconnect, and restart paths then cannot create a second settlement or celebration.
        storage.markSettlementFounded(key);
        storage.setDirty();

        level.setBlock(boardPos, DispatcherBlocks.DISPATCH_BOARD.get().defaultBlockState(), Block.UPDATE_ALL);
        Villager villager = EntityType.VILLAGER.create(level, null, boardPos, MobSpawnType.EVENT, false, false);
        if (villager != null) {
            villager.moveTo(boardPos.getX() + 0.5D, boardPos.getY() + 1.0D, boardPos.getZ() + 0.5D, level.random.nextFloat() * 360.0F, 0.0F);
            villager.setVillagerData(villager.getVillagerData().setProfession(DispatcherProfession.DISPATCHER.get()));
        }
        if (villager != null && level.addFreshEntity(villager)) {
            // Hire it at this board, as the game does when a villager takes a job by itself: the board's one place, the
            // memory of it, and the brain of its new profession. Without these it drops the job on its first tick.
            level.getPoiManager().take(DispatcherProfession.DISPATCHER.get().heldJobSite(), (type, pos) -> pos.equals(boardPos), boardPos, 1)
                    .ifPresent(pos -> villager.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), pos)));
            villager.refreshBrain(level);
        } else {
            CourierCraftMod.LOGGER.warn("The new post at {} has no Dispatcher: the game refused the villager. Its Dispatch Board works without one", boardPos);
        }
        // A short, server-visible fireworks burst is intentionally tied to the same durable claim.
        level.sendParticles(ParticleTypes.FIREWORK, boardPos.getX() + 0.5D, boardPos.getY() + 2.0D, boardPos.getZ() + 0.5D,
                24, 0.5D, 0.5D, 0.5D, 0.12D);
        return true;
    }

    static String settlementKey(DeliveryContract contract) {
        return contract.destinationDimension() + ":" + contract.destinationRegionX() + ":" + contract.destinationRegionZ();
    }

    /**
     * The surface at {@code column}'s (x, z): the first non-motion-blocking position above the
     * highest motion-blocking block, fluids included, so the top of water is an acceptable
     * surface. {@code MOTION_BLOCKING_NO_LEAVES} ignores more than leaves: it also skips every block
     * the game doesn't call solid, such as snow layers, carpets and the sloped layers other mods put
     * on natural hills. Those are ground to stand on, so the board goes on top of them, where a
     * player would place it, and they stay as they are. {@code null} when the column has nothing to
     * stand on at all (e.g. an unbroken void), when there is no room above it within the build
     * height limit, when leaves sit in the board cell, or when the board cell and the villager's two
     * cells above it are not all clear.
     */
    static BlockPos findSurfacePoint(ServerLevel level, BlockPos column) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX(), column.getZ());
        if (y <= level.getMinBuildHeight()) {
            return null;
        }
        BlockPos boardPos = new BlockPos(column.getX(), y, column.getZ());
        for (int partial = 0; partial < MAX_PARTIAL_BLOCKS && isPartialGround(level, boardPos); partial++) {
            boardPos = boardPos.above();
        }
        if (boardPos.getY() + 2 > level.getMaxBuildHeight() - 1) {
            return null;
        }
        if (level.getBlockState(boardPos).getFluidState().isEmpty() && !isClear(level, boardPos)) {
            return null;
        }
        return isClear(level, boardPos.above()) && isClear(level, boardPos.above(2)) ? boardPos : null;
    }

    /** A block with a top to stand on that the height map doesn't count. A canopy is not ground. */
    static boolean isPartialGround(LevelReader level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.is(BlockTags.LEAVES) && state.getFluidState().isEmpty() && !state.getCollisionShape(level, pos).isEmpty();
    }

    /** Air, or a wild plant or thin snow that gives way: nothing that anybody would miss. */
    static boolean isClear(LevelReader level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isAir() || state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty()
                && (state.canBeReplaced() || state.is(BlockTags.SMALL_FLOWERS) || state.is(BlockTags.TALL_FLOWERS));
    }
}
