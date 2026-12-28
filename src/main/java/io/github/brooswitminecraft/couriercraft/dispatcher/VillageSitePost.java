package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Gives a village site that got no village somebody to deal with: a Dispatch Board with a bell on top and one ordinary
 * villager beside it, who takes the job at the board by itself, as any villager does.
 *
 * <p>This is a step of world generation, the last one of every chunk, and that is what keeps it to one post for each
 * site: the game runs it once, when it makes the land, and saves what it left together with the land. So it needs no
 * list of its own, a reload or restart can't repeat it, and land that exists already never gets one. It never makes
 * land; it only runs where the game does. The game would let this step build in the chunks around it too, and those may
 * have been made long ago, so everything stays inside the site's own chunk, the only one sure to be new.
 *
 * <p>It runs on the threads that make land, several at a time. So it reads only what the game hands it for this chunk
 * and never waits for the server.
 */
public final class VillageSitePost extends Feature<NoneFeatureConfiguration> {
    public static final DeferredRegister<Feature<?>> FEATURES = DeferredRegister.create(Registries.FEATURE, CourierCraftMod.MODID);
    public static final DeferredHolder<Feature<?>, VillageSitePost> VILLAGE_SITE_POST = FEATURES.register("village_site_post", VillageSitePost::new);

    /** Farther than this from the ground as it was before anything grew on it is a treetop or a hole. */
    private static final int GROWTH = 4;

    private VillageSitePost() {
        super(NoneFeatureConfiguration.CODEC);
    }

    /** What a post changes, in this order, and where its villager stands. Everything is in one chunk. */
    record Plan(BlockPos board, Map<BlockPos, BlockState> blocks, BlockPos villager) {}

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        // Only what the interface offers: another mod may hand on the game's level in a wrapper of its own, to guard what is written.
        WorldGenLevel land = context.level();
        ServerLevel level = land.getLevel();
        ChunkPos site = new ChunkPos(context.origin());
        if (!VillagePlacementService.isSite(level, site)) {
            return false;
        }
        ChunkAccess own = land.getChunk(site.x, site.z);
        if (!isNew(own) || VillagePlacementService.ground(level, own) == VillagePlacementService.Ground.OCEAN) {
            return false;
        }
        List<StructureStart> here = buildings(land, own);
        if (here.stream().anyMatch(start -> isVillage(level, start.getStructure()))) {
            return false;
        }
        Plan plan = plan(land, site, here.stream().flatMap(start -> start.getPieces().stream()).map(StructurePiece::getBoundingBox).toList());
        if (plan == null) {
            CourierCraftMod.LOGGER.info("The village site at {} in {} has no safe place for a post", site, level.dimension().location());
            return false;
        }
        Villager villager = new Villager(EntityType.VILLAGER, level, VillagerType.byBiome(land.getBiome(plan.villager())));
        villager.moveTo(plan.villager().getX() + 0.5D, plan.villager().getY(), plan.villager().getZ() + 0.5D, context.random().nextFloat() * 360.0F, 0.0F);
        if (!put(land, plan, villager)) {
            CourierCraftMod.LOGGER.warn("The post at the village site at {} in {} could not be placed, so nothing was", site, level.dimension().location());
            return false;
        }
        return true;
    }

    /** Whether the game is making this chunk right now for the first time, and no board is in it yet. */
    private static boolean isNew(ChunkAccess chunk) {
        return chunk instanceof ProtoChunk && !(chunk instanceof ImposterProtoChunk) && !chunk.isUpgrading()
                && chunk.getBlockEntitiesPos().stream().noneMatch(pos -> chunk.getBlockState(pos).is(DispatcherBlocks.DISPATCH_BOARD.get()));
    }

    /** What starts in this chunk or reaches into it. The game has settled that for every chunk around before this step, so nothing is made for it. */
    private static List<StructureStart> buildings(WorldGenLevel land, ChunkAccess own) {
        Set<StructureStart> found = new LinkedHashSet<>(own.getAllStarts().values());
        own.getAllReferences().forEach((structure, chunks) -> {
            for (long from : chunks) {
                found.add(land.getChunk(ChunkPos.getX(from), ChunkPos.getZ(from), ChunkStatus.STRUCTURE_STARTS).getStartForStructure(structure));
            }
        });
        return found.stream().filter(start -> start != null && start.isValid()).toList();
    }

    /** All of it or nothing: if one block or the villager is refused, the land is again as it was. */
    static boolean put(WorldGenLevel land, Plan plan, Villager villager) {
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, BlockState> block : plan.blocks().entrySet()) {
            before.put(block.getKey(), land.getBlockState(block.getKey()));
            if (!land.setBlock(block.getKey(), block.getValue(), Block.UPDATE_CLIENTS) || land.getBlockState(block.getKey()) != block.getValue()) {
                return undo(land, before);
            }
        }
        return land.addFreshEntity(villager) || undo(land, before);
    }

    /** Always false. */
    private static boolean undo(WorldGenLevel land, Map<BlockPos, BlockState> before) {
        before.entrySet().stream().toList().reversed().forEach(block -> {
            if (land.getBlockState(block.getKey()) != block.getValue()
                    && (!land.setBlock(block.getKey(), block.getValue(), Block.UPDATE_CLIENTS) || land.getBlockState(block.getKey()) != block.getValue())) {
                CourierCraftMod.LOGGER.error("Could not put back {} at {}", block.getValue(), block.getKey());
            }
        });
        return false;
    }

    /** The game's own villages, and whatever else a datapack or mod puts among them or calls one. */
    private static boolean isVillage(ServerLevel level, Structure structure) {
        return level.registryAccess().registryOrThrow(Registries.STRUCTURE).wrapAsHolder(structure).is(StructureTags.VILLAGE)
                || level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).getOrThrow(BuiltinStructureSets.VILLAGES).structures().stream()
                        .anyMatch(village -> village.structure().value() == structure);
    }

    /**
     * Where the post goes in this chunk: the board on the dry ground nearest to its middle, with the villager one step
     * beside it at the same height. Only where the chunk has no such place, as in a lake or river, the post gets a
     * footing. Null if there is no room for that either.
     */
    @Nullable
    static Plan plan(WorldGenLevel land, ChunkPos site, List<BoundingBox> buildings) {
        List<BlockPos> columns = BlockPos.betweenClosedStream(site.getMinBlockX(), 0, site.getMinBlockZ(), site.getMaxBlockX(), 0, site.getMaxBlockZ())
                .map(BlockPos::immutable).sorted(Comparator.comparingDouble(column -> column.distSqr(site.getMiddleBlockPosition(0)))).toList();
        for (BlockPos column : columns) {
            BlockPos board = ground(land, buildings, column.getX(), column.getZ());
            if (board == null) {
                continue;
            }
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos beside = board.relative(side);
                if (new ChunkPos(beside).equals(site) && beside.equals(ground(land, buildings, beside.getX(), beside.getZ()))) {
                    Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
                    // A thin layer on the ground, as snow or sloped hills have, gives way: from on top of it nobody reaches the board.
                    if (SettlementFounder.isPartialGround(land, beside)) {
                        blocks.put(beside, Blocks.AIR.defaultBlockState());
                    }
                    return finish(board, blocks, beside);
                }
            }
        }
        return columns.stream().map(column -> footing(land, site, buildings, column.getX(), column.getZ())).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static Plan finish(BlockPos board, Map<BlockPos, BlockState> blocks, BlockPos villager) {
        blocks.put(board, DispatcherBlocks.DISPATCH_BOARD.get().defaultBlockState());
        blocks.put(board.above(), Blocks.BELL.defaultBlockState());
        return new Plan(board, blocks, villager);
    }

    /**
     * Three by three planks level with the water, or with the highest ground among them, where there is water, ice or
     * nothing to stand on; good ground stays. Never in lava, on a tree or in a building.
     */
    @Nullable
    private static Plan footing(WorldGenLevel land, ChunkPos site, List<BoundingBox> buildings, int x, int z) {
        if (x == site.getMinBlockX() || x == site.getMaxBlockX() || z == site.getMinBlockZ() || z == site.getMaxBlockZ()) {
            return null;
        }
        int y = land.getMinBuildHeight();
        for (BlockPos column : BlockPos.betweenClosed(x - 1, 0, z - 1, x + 1, 0, z + 1)) {
            y = Math.max(y, land.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column.getX(), column.getZ()));
        }
        BlockPos board = new BlockPos(x, y, z);
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        for (BlockPos column : BlockPos.betweenClosed(board.offset(-1, 0, -1), board.offset(1, 0, 1))) {
            BlockPos top = column.immutable();
            if (!isOpen(land, buildings, top)) {
                return null;
            }
            BlockState below = land.getBlockState(top.below());
            if (isGround(below)) {
                continue;
            }
            if (!below.getFluidState().is(FluidTags.WATER) && !below.is(BlockTags.ICE) && !SettlementFounder.isClear(land, top.below())
                    && !SettlementFounder.isPartialGround(land, top.below()) || below.hasBlockEntity() || below.is(BlockTags.LEAVES) || below.is(BlockTags.LOGS)) {
                return null;
            }
            blocks.put(top.below(), Blocks.OAK_PLANKS.defaultBlockState());
            if (!top.equals(board) && !land.isEmptyBlock(top)) {
                blocks.put(top, Blocks.AIR.defaultBlockState());
            }
        }
        BlockPos villager = board.east();
        if (SettlementFounder.isPartialGround(land, villager)) {
            blocks.put(villager, Blocks.AIR.defaultBlockState());
        }
        return finish(board, blocks, villager);
    }

    /** Whether this is the board of such a post. */
    static boolean isPost(LevelReader level, BlockPos board) {
        return level.getBlockState(board).is(DispatcherBlocks.DISPATCH_BOARD.get()) && level.getBlockState(board.above()).is(Blocks.BELL);
    }

    /** The space on top of natural, dry and harmless ground in this column, with nothing in it but plants or one thin layer, or null. */
    @Nullable
    private static BlockPos ground(WorldGenLevel land, List<BoundingBox> buildings, int x, int z) {
        BlockPos top = new BlockPos(x, land.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
        return isOpen(land, buildings, top) && isGround(land.getBlockState(top.below())) ? top : null;
    }

    /** Whether there is room to stand and to build here, near the ground, outside of buildings and away from lava and fire. */
    private static boolean isOpen(WorldGenLevel land, List<BoundingBox> buildings, BlockPos top) {
        int x = top.getX(), z = top.getZ();
        if (top.getY() <= land.getMinBuildHeight() || top.getY() + 2 >= land.getMaxBuildHeight()
                || !SettlementFounder.isClear(land, top) && !SettlementFounder.isPartialGround(land, top)
                || !SettlementFounder.isClear(land, top.above()) || !SettlementFounder.isClear(land, top.above(2)) || land.getBlockState(top).hasBlockEntity()
                || Math.abs(top.getY() - land.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z)) > GROWTH
                || buildings.stream().anyMatch(box -> box.intersects(x, z, x, z) && box.minY() <= top.getY() + 3 && box.maxY() >= top.getY() - 3)) {
            return false;
        }
        for (BlockPos near : BlockPos.betweenClosed(top.offset(-2, -1, -2), top.offset(2, 2, 2))) {
            BlockState state = land.getBlockState(near);
            if (state.getFluidState().is(FluidTags.LAVA) || state.is(BlockTags.FIRE)) {
                return false;
            }
        }
        return true;
    }

    /** Only for the block under what the height map gives, or one that is checked to be free above. */
    private static boolean isGround(BlockState state) {
        return state.blocksMotion() && state.getFluidState().isEmpty() && !state.is(BlockTags.LEAVES) && !state.is(BlockTags.LOGS) && !state.is(BlockTags.ICE)
                && !state.is(BlockTags.CAMPFIRES) && !state.is(Blocks.MAGMA_BLOCK) && !state.is(Blocks.CACTUS) && !state.is(Blocks.BAMBOO) && !state.is(Blocks.POWDER_SNOW);
    }
}
