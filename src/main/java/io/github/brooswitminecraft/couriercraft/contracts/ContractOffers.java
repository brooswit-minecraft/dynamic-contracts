package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.dispatcher.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;
import java.util.*;

public final class ContractOffers {
    public record Origin(UUID id,BlockPos pos,String profession){}
    public record Offer(ContractInstance plan,double distance,String description,long duration){}
    private ContractOffers(){}
    public static Optional<ContractCatalog.Role> role(Villager villager,ServerLevel level){
        String profession=BuiltInRegistries.VILLAGER_PROFESSION.getKey(villager.getVillagerData().getProfession()).toString();
        var matches=ContractData.current().roles().values().stream()
            .filter(r->r.profession().equals(profession)).filter(r->r.jobSite().isEmpty()||villager.getBrain().getMemory(MemoryModuleType.JOB_SITE)
                .filter(pos->pos.dimension().equals(level.dimension())&&level.hasChunkAt(pos.pos()))
                .map(pos->BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos.pos()).getBlock()).toString().equals(r.jobSite())).orElse(false))
            .sorted(Comparator.comparing((ContractCatalog.Role r)->r.jobSite().isEmpty()).thenComparing(ContractCatalog.Role::id)).toList();
        String key="DynamicContractsRole";var data=villager.getPersistentData();
        if(matches.isEmpty()){data.remove(key);return Optional.empty();}
        var first=matches.getFirst();String prior=data.getString(key);
        var role=matches.stream().filter(r->r.jobSite().isEmpty()==first.jobSite().isEmpty()&&r.id().equals(prior)).findFirst().orElse(first);
        data.putString(key,role.id());return Optional.of(role);
    }
    public static List<Offer> generate(ServerPlayer player,ServerLevel level,Origin origin,ContractCatalog.Role role){
        int rank=ContractStorage.of(player.server).journal().rank(player.getUUID());
        List<Offer> result=new ArrayList<>();
        long now=player.server.overworld().getGameTime(),day=now/24000;
        for(String key:role.offers()){
            ContractDefinition d=ContractData.current().contracts().get(key);
            if(d==null||!d.available(rank))continue;
            // Peaceful removes every monster at once, so a marked group could never be defeated there.
            if(level.getDifficulty()==net.minecraft.world.Difficulty.PEACEFUL&&d.steps().stream().anyMatch(step->step.action()==ContractDefinition.Action.SPAWN_ENCOUNTER))continue;
            Random random=new Random(level.getSeed()^origin.id().getMostSignificantBits()^origin.id().getLeastSignificantBits()^day^key.hashCode());
            Map<String,ContractInstance.Target> chosen=new HashMap<>();
            boolean valid=true;
            for(var e:d.selectors().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()){
                var target=select(player,level,origin,e.getValue(),rank,random,chosen.values());
                if(target==null){valid=false;break;}chosen.put(e.getKey(),target);
            }
            if(!valid)continue;
            ContractInstance plan=ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,chosen,now,rank,point(level,origin.pos(),origin.id(),0,0));
            result.add(new Offer(plan,plan.plannedDistance(),d.description(),d.deadlineTicks()));
        }
        return List.copyOf(result);
    }
    private static ContractInstance.Target point(ServerLevel level,BlockPos p,UUID id,int regionX,int regionZ){
        return new ContractInstance.Target(level.dimension().location().toString(),p.getX(),p.getY(),p.getZ(),id,regionX,regionZ);
    }
    private static ContractInstance.Target select(ServerPlayer player,ServerLevel level,Origin origin,ContractDefinition.Selector s,
            int rank,Random random,Collection<ContractInstance.Target> used){
        BlockPos pos=origin.pos();
        int lo=s.minDistance(),hi=Math.max(lo,s.maxDistance());
        return switch(s.kind()){
            case SOURCE->point(level,pos,origin.id(),0,0);
            case LOCAL_VILLAGER->{
                int range=Math.min(128,hi==0?64:hi);
                var villagers=level.getEntitiesOfClass(Villager.class,new AABB(pos).inflate(range),
                    v->v.isAlive()&&!v.getUUID().equals(origin.id())&&v.blockPosition().distSqr(pos)>=lo*(double)lo&&v.blockPosition().distSqr(pos)<=range*(double)range&&
                        (s.profession().isEmpty()||BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString().equals(s.profession()))
                        &&used.stream().noneMatch(t->v.getUUID().equals(t.participant())));
                villagers.sort(Comparator.comparing(v->v.getUUID().toString()));
                if(villagers.isEmpty())yield null;
                var v=villagers.get(random.nextInt(villagers.size()));yield point(level,v.blockPosition(),v.getUUID(),0,0);
            }
            case NEIGHBOR_VILLAGE,OTHER_VILLAGE,POTENTIAL_SETTLEMENT->{
                int rings=s.kind()==ContractDefinition.Selection.NEIGHBOR_VILLAGE?1:Math.min(5,rank+1);
                var candidates=VillagePlacementService.findPredictedVillages(level,pos,rings,32,random.nextLong());
                ContractInstance.Target found=null;
                for(var v:candidates){
                    if(s.kind()==ContractDefinition.Selection.OTHER_VILLAGE&&v.ring()<2)continue;
                    if(v.approxDistance()<lo||(hi>0&&v.approxDistance()>hi*(double)rank))continue;
                    var q=v.targetBlockPos();var region=v.identity().region();
                    if(used.stream().anyMatch(t->t.x()==q.getX()&&t.z()==q.getZ()))continue;
                    if(s.kind()==ContractDefinition.Selection.POTENTIAL_SETTLEMENT&&
                       (DeliveryContractStorage.of(player.server).hasFoundedSettlement(level.dimension().location()+":"+region.x()+":"+region.z())||
                        SettlementFounder.existingPostOrVillage(level,q)))continue;
                    found=new ContractInstance.Target(level.dimension().location().toString(),q.getX(),q.getY(),q.getZ(),null,region.x(),region.z(),s.profession());break;
                }
                yield found;
            }
            case NEARBY->{
                ContractInstance.Target found=null;
                int max=hi==0?64:Math.max(lo,Math.min(20_000,hi*rank));
                for(int tries=0;tries<32;tries++){
                    double angle=random.nextDouble()*Math.PI*2;
                    int distance=lo+random.nextInt(max-lo+1);
                    BlockPos q=pos.offset((int)Math.round(Math.cos(angle)*distance),0,(int)Math.round(Math.sin(angle)*distance));
                    if(!level.getWorldBorder().isWithinBounds(q)||used.stream().anyMatch(t->Math.hypot(t.x()-q.getX(),t.z()-q.getZ())<12))continue;
                    found=point(level,q,null,0,0);break;
                }
                yield found;
            }
        };
    }
}
