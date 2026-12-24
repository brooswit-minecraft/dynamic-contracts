package io.github.brooswitminecraft.couriercraft.contracts;

import com.google.gson.JsonElement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.*;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import java.util.*;

/** Datapacks reuse these selectors and steps. Both folders are loaded together as one validated snapshot. */
public final class ContractData {
    private static volatile ContractCatalog.Snapshot current=ContractCatalog.Snapshot.empty();
    private ContractData(){}
    public static ContractCatalog.Snapshot current(){return current;}
    public static void register(AddReloadListenerEvent event){
        event.addListener(new SimpleJsonResourceReloadListener(ContractCatalog.GSON,"dynamic_contracts"){
            @Override protected void apply(Map<ResourceLocation,JsonElement> data,ResourceManager resources,ProfilerFiller profiler){
                Map<String,ContractDefinition> contracts=new HashMap<>();Map<String,ContractCatalog.Role> roles=new HashMap<>();
                for(var e:data.entrySet()){
                    String path=e.getKey().getPath(),ns=e.getKey().getNamespace();
                    if(path.startsWith("contracts/")){String id=ns+":"+path.substring(10);contracts.put(id,ContractCatalog.parseContract(id,e.getValue()));}
                    else if(path.startsWith("roles/")){String id=ns+":"+path.substring(6);roles.put(id,ContractCatalog.parseRole(id,e.getValue()));}
                    else throw new IllegalArgumentException("Unknown Dynamic Contracts data path "+path);
                }
                current=new ContractCatalog.Snapshot(contracts,roles);
            }
        });
    }
}
