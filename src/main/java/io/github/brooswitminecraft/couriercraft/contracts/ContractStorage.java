package io.github.brooswitminecraft.couriercraft.contracts;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import java.util.*;

/** Own saved data for new contracts; legacy dynamicvehicles_contracts remains unchanged and readable. */
public final class ContractStorage extends SavedData {
    public static final String NAME="dynamiccontracts_instances";
    private final ContractJournal journal=new ContractJournal();
    public static ContractStorage of(MinecraftServer server){
        return server.overworld().getDataStorage().computeIfAbsent(new SavedData.Factory<>(ContractStorage::new,ContractStorage::load,null),NAME);
    }
    public ContractJournal journal(){return journal;}
    public static ContractStorage load(CompoundTag tag, HolderLookup.Provider registries){
        ContractStorage result=new ContractStorage();
        int version=tag.getInt("Schema");
        if(version!=1&&version!=2)throw new IllegalArgumentException("Unsupported Dynamic Contracts save schema "+version);
        List<ContractJournal.ScoreEntry> scores=new ArrayList<>();ListTag stored=tag.getList("Scores",Tag.TAG_STRING);for(int i=0;i<stored.size();i++)scores.add(ContractCatalog.GSON.fromJson(stored.getString(i),ContractJournal.ScoreEntry.class));
        result.journal.restore(read(tag.getList("Active",Tag.TAG_STRING)),read(tag.getList("Completed",Tag.TAG_STRING)),scores,version==1);if(version==1)result.setDirty();
        return result;
    }
    private static List<ContractInstance> read(ListTag list){
        List<ContractInstance> result=new ArrayList<>();
        for(int i=0;i<list.size();i++)result.add(ContractCatalog.GSON.fromJson(list.getString(i),ContractInstance.class));
        return result;
    }
    private static ListTag write(List<ContractInstance> instances){
        ListTag list=new ListTag();for(var i:instances)list.add(StringTag.valueOf(ContractCatalog.GSON.toJson(i)));return list;
    }
    @Override public CompoundTag save(CompoundTag tag,HolderLookup.Provider registries){
        tag.putInt("Schema",2);ListTag scores=new ListTag();for(var entry:journal.allScores())scores.add(StringTag.valueOf(ContractCatalog.GSON.toJson(entry)));tag.put("Scores",scores);tag.put("Active",write(journal.allActive()));tag.put("Completed",write(journal.allCompleted()));return tag;
    }
}
