package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Server-side destination-discovery service: given a level and an origin
 * position, enumerates vanilla Village structure-placement regions in
 * distance rings (via {@link RingMath}) and returns their predicted
 * placement chunks. A place counts whether or not a village ever stands
 * there; only {@link Ground#OCEAN} doesn't.
 *
 * <ul>
 *   <li><b>Candidate enumeration</b> uses the placement the LIVE chunk
 *   generator itself actually consults for the {@code minecraft:villages}
 *   structures: {@link ServerLevel#getChunkSource()}'s
 *   {@link ChunkGeneratorStructureState#getPlacementsForStructure}, not the
 *   raw {@link StructureSet#placement()} off the registry. The generator's
 *   structure-state is authoritative because it is already filtered to this
 *   dimension's actual biome source (a placement for a structure whose
 *   biomes don't exist here is simply absent from it), so it can never hand
 *   back a placement that the real generator would never use to place a
 *   village in this level. Candidate chunks come from its own
 *   {@link RandomSpreadStructurePlacement#getPotentialStructureChunk}
 *   — the same seed+spacing+separation+salt math the world generator itself
 *   uses to decide where a village CAN go. This is driven purely by the
 *   world seed and the structure-set settings; nothing here scans blocks or
 *   chunks to find candidates.</li>
 *   <li><b>No generation, no village</b>: nothing here loads or generates a
 *   chunk, starts a structure, runs a structure's own rule or reads what is
 *   stored. Whether land exists and what stands on it makes no difference.</li>
 *   <li><b>Ocean</b>: one look at the generator's biome in the middle of the
 *   place, the look world generation itself takes before it builds any land.
 *   That is cheap, but a terrain mod may make the caller wait while it is
 *   building that same land for somebody else. So the look runs on a thread
 *   of its own and the server thread only sees what is known
 *   {@link #atOnce} ({@link VillageSearch}, {@link BoardOpenings}). An answer
 *   is kept for good ({@link VillageSites}).</li>
 * </ul>
 */
public final class VillagePlacementService {

    /** What a predicted place stands on by the generator's biomes. */
    public enum Ground {
        LAND, OCEAN,
        /** The generator failed to say. Nothing leads there, nothing else takes its turn, and it isn't remembered. */
        UNKNOWN
    }

    /** So many places wait or are looked at together for all boards of a server; what doesn't fit asks again later. */
    static final int CAPACITY = 64;
    private static final long STOP_SECONDS = 5;

    /** One for each server that runs, so that nothing asked for one server reaches the next. */
    private static volatile VillageSearch search = new VillageSearch(CAPACITY);

    private VillagePlacementService() {
    }

    /**
     * @param level   the dimension to search in
     * @param origin  the search's origin position (typically the dispatcher's
     *                source village)
     * @param maxRing the furthest ring (inclusive) to search before giving up
     * @param slots   how many places to return at most
     * @param orderSeed deterministic Dispatcher UUID + Minecraft-day seed
     *                  controlling the order within each ring
     * @return predicted vanilla Village placement chunks, nearest ring first;
     *         never includes the origin's own region
     */
    public static List<PredictedVillage> findPredictedVillages(
            ServerLevel level, BlockPos origin, int maxRing, int slots, long orderSeed) {
        RandomSpreadStructurePlacement placement = slots <= 0 ? null : placement(level);
        if (placement == null) {
            return List.of();
        }
        RegionCoord originRegion = toRegion(origin, placement.spacing());

        // destinationRingsUpTo visits rings nearest-first and shuffles only
        // within a ring. Thus level 1 examines exactly its eight adjacent
        // placement regions, including diagonals and excluding ring 0.
        return RingMath.collectUpToSlots(RingMath.destinationRingsUpTo(originRegion, maxRing, orderSeed), slots,
                region -> place(level, placement, origin, originRegion, region));
    }

    /**
     * The places the villagers and boards of one region send couriers of one rank to, in the order they prefer them:
     * exactly the ring of placement regions with that number around their own, 8 for the first, 16 for the second, and
     * none nearer or farther. The order hangs on the world, the dimension, the home region and the ring. So all of a
     * region share one route, whoever asks, and nothing changes it with time or with what is generated.
     *
     * @param home where the villager or board belongs, not where it happens to walk
     */
    public static List<PredictedVillage> sitesInRing(ServerLevel level, BlockPos home, int ring) {
        RandomSpreadStructurePlacement placement = ring < 1 ? null : placement(level);
        if (placement == null) {
            return List.of();
        }
        RegionCoord homeRegion = toRegion(home, placement.spacing());
        long order = RingMath.orderSeed(level.getSeed(), level.dimension().location().toString(), homeRegion);
        return RingMath.shuffleRing(RingMath.regionsInRing(homeRegion, ring), order, ring).stream()
                .map(region -> place(level, placement, home, homeRegion, region)).toList();
    }

    /** How this dimension's generator spreads villages; null if it can't have any, or a datapack spreads them in some other way. */
    @Nullable
    private static RandomSpreadStructurePlacement placement(ServerLevel level) {
        ChunkGeneratorStructureState generatorState = level.getChunkSource().getGeneratorState();
        return level.registryAccess().registryOrThrow(Registries.STRUCTURE_SET)
                .getHolderOrThrow(BuiltinStructureSets.VILLAGES).value().structures().stream()
                .flatMap(village -> generatorState.getPlacementsForStructure(village.structure()).stream())
                .filter(RandomSpreadStructurePlacement.class::isInstance)
                .map(RandomSpreadStructurePlacement.class::cast)
                .findFirst().orElse(null);
    }

    private static PredictedVillage place(ServerLevel level, RandomSpreadStructurePlacement placement, BlockPos origin,
            RegionCoord originRegion, RegionCoord region) {
        ChunkPos chunk = placement.getPotentialStructureChunk(
                level.getSeed(), region.x() * placement.spacing(), region.z() * placement.spacing());
        BlockPos target = new BlockPos(chunk.getMiddleBlockX(), origin.getY(), chunk.getMiddleBlockZ());
        return new PredictedVillage(new VillageIdentity(region, level.dimension()), RingMath.ringOf(originRegion, region),
                horizontalDistance(origin, target), target);
    }

    /** What this place stands on, waiting for the generator if need be: not for use while players wait for the server. */
    public static Ground ground(ServerLevel level, PredictedVillage village) {
        ChunkPos chunk = new ChunkPos(village.targetBlockPos());
        Ground known = atOnce(level, chunk);
        if (known == null) {
            search.now(new VillageSearch.Place(level, chunk), look(level, chunk));
            known = atOnce(level, chunk);
        }
        return known != null ? known : Ground.UNKNOWN;
    }

    /** Whether the world's seed allows a village to start in this chunk. From any thread. */
    static boolean isSite(ServerLevel level, ChunkPos chunk) {
        RandomSpreadStructurePlacement placement = placement(level);
        return placement != null && placement.getPotentialStructureChunk(level.getSeed(), chunk.x, chunk.z).equals(chunk);
    }

    /**
     * What the place in this chunk stands on, once its land has been made: what was found out earlier, so that it is the
     * same for couriers and for the land, or else the biome the generator wrote into it, which is then kept. From any
     * thread, and without waiting for anything.
     */
    static Ground ground(ServerLevel level, ChunkAccess made) {
        ChunkPos chunk = made.getPos();
        VillageSites sites = VillageSites.loaded(level);
        Ground known = sites == null ? null : sites.at(chunk);
        if (known != null) {
            return known;
        }
        Ground ground = made.getNoiseBiome(QuartPos.fromBlock(chunk.getMiddleBlockX()), QuartPos.fromBlock(level.getMaxBuildHeight() - 1),
                QuartPos.fromBlock(chunk.getMiddleBlockZ())).is(BiomeTags.IS_OCEAN) ? Ground.OCEAN : Ground.LAND;
        level.getServer().execute(() -> VillageSites.of(level).keep(chunk, ground));
        return ground;
    }

    /** What is known about this place without waiting for anything, or null; never {@link Ground#UNKNOWN}. Server thread only. */
    static Ground atOnce(ServerLevel level, ChunkPos chunk) {
        VillageSites sites = VillageSites.of(level);
        Ground known = sites.at(chunk);
        if (known == null) {
            known = search.known(new VillageSearch.Place(level, chunk));
            if (known != null) {
                known = sites.keep(chunk, known);
            }
        }
        return known;
    }

    /**
     * Has a place looked at without holding up the caller. Server thread only.
     *
     * @return what is over once {@link #atOnce} may know more, and never needs the server thread for that; null when
     *         too many places wait already or the server stops, which says nothing about the place
     */
    static VillageSearch.Question ask(Object asker, ServerLevel level, ChunkPos chunk) {
        return search.ask(asker, new VillageSearch.Place(level, chunk), () -> look(level, chunk));
    }

    /** The asker doesn't wait for this any more. */
    static void leave(Object asker, VillageSearch.Question question) {
        search.leave(asker, question);
    }

    /** Takes what a look at this place needs from the server; the look itself may run anywhere. */
    private static VillageSearch.Look look(ServerLevel level, ChunkPos chunk) {
        BiomeSource biomes = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler climate = level.getChunkSource().randomState().sampler();
        // The biome of the surface: high above it no cave biome gets in the way.
        int x = QuartPos.fromBlock(chunk.getMiddleBlockX()), y = QuartPos.fromBlock(level.getMaxBuildHeight() - 1), z = QuartPos.fromBlock(chunk.getMiddleBlockZ());
        return question -> biomes.getNoiseBiome(x, y, z, climate).is(BiomeTags.IS_OCEAN) ? Ground.OCEAN : Ground.LAND;
    }

    public static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            VillageSites.of(level);
        }
    }

    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            VillageSites.unload(level);
            search.forget(place -> place.dimension().equals(level.dimension()));
        }
    }

    public static void onServerAboutToStart(ServerAboutToStartEvent event) {
        VillageSearch last = search;
        search = new VillageSearch(CAPACITY);
        last.close(0, TimeUnit.SECONDS);
    }

    /** Before the levels close, so that nothing looks into them while they do. */
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!search.close(STOP_SECONDS, TimeUnit.SECONDS)) {
            CourierCraftMod.LOGGER.warn("The look at village places is still busy with one; the server stops without waiting for it any longer");
        }
    }

    /** A server that crashed never said that it was stopping. */
    public static void onServerStopped(ServerStoppedEvent event) {
        VillageSites.unloadAll();
        search.close(0, TimeUnit.SECONDS);
    }

    static void forget() {
        search.forget(place -> true);
    }

    /** How many places were looked at or taken for it so far instead of answered from memory. */
    static long examined() {
        return search.asked();
    }

    /** How many places wait or are being looked at. */
    static int searching() {
        return search.size();
    }

    /** The search of the server that runs. */
    static VillageSearch search() {
        return search;
    }

    /** The thread that works places out, and what waits for it. */
    static ThreadPoolExecutor worker() {
        return search.worker();
    }

    private static RegionCoord toRegion(BlockPos pos, int spacingInChunks) {
        int chunkX = SectionPos.blockToSectionCoord(pos.getX());
        int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
        return new RegionCoord(Math.floorDiv(chunkX, spacingInChunks), Math.floorDiv(chunkZ, spacingInChunks));
    }

    /** Horizontal (X/Z-only) block distance — deliberately ignores Y. */
    private static double horizontalDistance(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

}
