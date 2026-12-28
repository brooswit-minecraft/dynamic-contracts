package io.github.brooswitminecraft.couriercraft.dispatcher;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which predicted village places of a dimension were found to be land and which ocean. Saved with the world, because a
 * destination must never change: a terrain generator may work a coast out a little differently once its land exists, and
 * an update of it may do so too. The first answer stays.
 */
final class VillageSites extends SavedData {
    static final String NAME = "dynamiccontracts_village_sites";

    /** What {@link #of} last gave for each running dimension, for threads that may not ask the level's storage. */
    private static final Map<ServerLevel, VillageSites> LOADED = new ConcurrentHashMap<>();

    private final Map<Long, Boolean> ocean = new ConcurrentHashMap<>();

    /** Server thread only. */
    static VillageSites of(ServerLevel level) {
        VillageSites sites = level.getDataStorage().computeIfAbsent(new Factory<>(VillageSites::new, VillageSites::load, null), NAME);
        LOADED.put(level, sites);
        return sites;
    }

    /** From any thread; null while the dimension is still being set up. */
    @Nullable
    static VillageSites loaded(ServerLevel level) {
        return LOADED.get(level);
    }

    static void unload(ServerLevel level) {
        LOADED.remove(level);
    }

    static void unloadAll() {
        LOADED.clear();
    }

    static VillageSites load(CompoundTag tag, HolderLookup.Provider registries) {
        VillageSites sites = new VillageSites();
        for (long chunk : tag.getLongArray("ocean")) {
            sites.ocean.put(chunk, true);
        }
        for (long chunk : tag.getLongArray("land")) {
            sites.ocean.put(chunk, false);
        }
        return sites;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLongArray("ocean", chunks(true));
        tag.putLongArray("land", chunks(false));
        return tag;
    }

    private long[] chunks(boolean ocean) {
        return this.ocean.entrySet().stream().filter(site -> site.getValue() == ocean).mapToLong(Map.Entry::getKey).sorted().toArray();
    }

    /** What was found out about this place, or null. */
    VillagePlacementService.Ground at(ChunkPos chunk) {
        Boolean found = ocean.get(chunk.toLong());
        return found == null ? null : found ? VillagePlacementService.Ground.OCEAN : VillagePlacementService.Ground.LAND;
    }

    /** For tests: as if nothing here had ever been looked at. */
    void forget() {
        ocean.clear();
    }

    /** Keeps an answer, unless there is one already. {@link VillagePlacementService.Ground#UNKNOWN} is none. */
    VillagePlacementService.Ground keep(ChunkPos chunk, VillagePlacementService.Ground ground) {
        if (ground == VillagePlacementService.Ground.UNKNOWN) {
            return ground;
        }
        if (ocean.putIfAbsent(chunk.toLong(), ground == VillagePlacementService.Ground.OCEAN) == null) {
            setDirty();
        }
        return at(chunk);
    }
}
