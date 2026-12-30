package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.level.storage.LevelResource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Own saved data for new contracts; legacy dynamicvehicles_contracts remains unchanged and readable. */
public final class ContractStorage extends SavedData {
    public static final String NAME="dynamiccontracts_instances";
    /** Quests, with their scores, have a file of their own. Versions before quests never open it, and find in {@link #NAME} what they wrote themselves. */
    public static final String QUESTS="dynamiccontracts_quests";
    private static final int SCHEMA=2,QUEST_SCHEMA=1;
    private final ContractJournal journal=new ContractJournal();
    private boolean read;
    private Quests quests;
    public static ContractStorage of(MinecraftServer server){
        var data=server.overworld().getDataStorage();var storage=plain(data);
        return storage.quests==null?open(data,server.getWorldPath(LevelResource.ROOT).resolve("data")):storage;
    }
    private static ContractStorage plain(DimensionDataStorage data){return data.computeIfAbsent(new SavedData.Factory<>(ContractStorage::new,ContractStorage::load,null),NAME);}
    /** Both files as one record. The folder is where this data keeps its files. */
    public static ContractStorage open(DimensionDataStorage data,Path folder){
        var storage=plain(data);if(storage.quests!=null)return storage;
        if(!storage.read)keep(folder,NAME);
        var quests=data.computeIfAbsent(new SavedData.Factory<Quests>(()->new Quests(storage.journal),(tag,registries)->{
            storage.journal.join(read(tag,QUEST_SCHEMA,true));var loaded=new Quests(storage.journal);loaded.used=loaded.read=true;return loaded;
        },null),QUESTS);
        if(!quests.read)keep(folder,QUESTS);
        storage.quests=quests;return storage;
    }
    /** Minecraft goes on with an empty record when it can't read a file, and later writes over the file. So a file that nobody could read is copied first; if even that fails, nothing goes on. */
    private static void keep(Path folder,String name){
        Path file=folder.resolve(name+".dat");if(!Files.exists(file))return;
        try{
            Path copy;int n=1;
            while(Files.exists(copy=folder.resolve(name+".unread-"+n+".dat"))&&Files.mismatch(file,copy)>=0)n++;
            if(!Files.exists(copy))Files.copy(file,copy);
            CourierCraftMod.LOGGER.error("This version can't read {}. It goes on without what is in there; the file is kept as {}.",file,copy);
        }catch(IOException e){throw new UncheckedIOException("Can't read "+file+" and can't keep a copy of it either",e);}
    }
    public ContractJournal journal(){return journal;}
    /** What {@link #QUESTS} holds. */
    public SavedData quests(){return quests;}
    @Override public void setDirty(boolean dirty){super.setDirty(dirty);if(dirty&&quests!=null&&(quests.used|=journal.hasQuests()))quests.setDirty(true);}
    public static ContractStorage load(CompoundTag tag, HolderLookup.Provider registries){
        ContractStorage result=new ContractStorage();result.journal.join(read(tag,SCHEMA,false));result.read=true;
        if(tag.getInt("Schema")==1)result.setDirty();
        return result;
    }
    private static ContractJournal read(CompoundTag tag,int newest,boolean quests){
        int version=tag.getInt("Schema");
        if(version<1||version>newest)throw new IllegalArgumentException("Unsupported Dynamic Contracts save schema "+version);
        List<ContractJournal.ScoreEntry> scores=new ArrayList<>();ListTag stored=tag.getList("Scores",Tag.TAG_STRING);for(int i=0;i<stored.size();i++)scores.add(ContractCatalog.GSON.fromJson(stored.getString(i),ContractJournal.ScoreEntry.class));
        var result=new ContractJournal();result.restore(read(tag.getList("Active",Tag.TAG_STRING),quests),read(tag.getList("Completed",Tag.TAG_STRING),quests),scores,!quests&&version==1);
        for(Tag news:tag.getList("News",Tag.TAG_COMPOUND)){var of=(CompoundTag)news;for(Tag text:of.getList("Texts",Tag.TAG_STRING))result.tell(of.getUUID("Player"),text.getAsString());}
        return result;
    }
    private static List<ContractInstance> read(ListTag list,boolean quests){
        List<ContractInstance> result=new ArrayList<>();
        for(int i=0;i<list.size();i++)result.add(ContractCatalog.GSON.fromJson(list.getString(i),ContractInstance.class));
        if(result.stream().anyMatch(i->i.quest()!=null!=quests))throw new IllegalArgumentException("Contract in the wrong file");
        return result;
    }
    private static ListTag write(List<?> rows){
        ListTag list=new ListTag();for(var row:rows)list.add(StringTag.valueOf(ContractCatalog.GSON.toJson(row)));return list;
    }
    private static CompoundTag write(CompoundTag tag,int schema,ContractJournal part){
        tag.putInt("Schema",schema);tag.put("Scores",write(part.allScores()));tag.put("Active",write(part.allActive()));tag.put("Completed",write(part.allCompleted()));return tag;
    }
    @Override public CompoundTag save(CompoundTag tag,HolderLookup.Provider registries){return write(tag,SCHEMA,journal.part(false));}
    private static final class Quests extends SavedData {
        private final ContractJournal journal;
        /** Whether the file was read, and whether there is or will be one. A world that never had a quest gets none. */
        private boolean read,used;
        private Quests(ContractJournal journal){this.journal=journal;}
        @Override public CompoundTag save(CompoundTag tag,HolderLookup.Provider registries){
            ListTag news=new ListTag();
            journal.allNews().forEach((player,texts)->{var of=new CompoundTag();of.putUUID("Player",player);ListTag all=new ListTag();for(String text:texts)all.add(StringTag.valueOf(text));of.put("Texts",all);news.add(of);});
            tag.put("News",news);
            return write(tag,QUEST_SCHEMA,journal.part(true));
        }
    }
}
