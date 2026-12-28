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
import java.util.function.Function;

public final class ContractOffers {
    /** @param home where the villager or board belongs; {@code pos} is where it is at the moment */
    public record Origin(UUID id,BlockPos pos,String profession,BlockPos home){
        public Origin(UUID id,BlockPos pos,String profession){this(id,pos,profession,pos);}
    }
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
    /** A villager without a workplace that is farther than this from where it was at home has moved. */
    static final int HOME_RANGE=128;
    /**
     * Where a villager belongs, so that its places don't change while it walks about: its workplace. One that has none
     * keeps its last workplace, or else the spot where it was first asked, until it has been taken somewhere else.
     */
    public static BlockPos home(Villager villager,ServerLevel level){
        String key="DynamicContractsHome",dimension=level.dimension().location().toString();
        var saved=villager.getPersistentData().getCompound(key);
        BlockPos here=villager.blockPosition(),last=saved.getString("Dimension").equals(dimension)?BlockPos.of(saved.getLong("Pos")):null;
        BlockPos home=villager.getBrain().getMemory(MemoryModuleType.JOB_SITE).filter(site->site.dimension().equals(level.dimension()))
            .map(net.minecraft.core.GlobalPos::pos).orElse(last!=null&&Math.hypot(last.getX()-here.getX(),last.getZ()-here.getZ())<=HOME_RANGE?last:here);
        saved.putString("Dimension",dimension);saved.putLong("Pos",home.asLong());villager.getPersistentData().put(key,saved);
        return home;
    }
    /** Waits for whatever isn't known about a place yet; a board opens through {@link BoardOpenings}, which doesn't. */
    public static List<Offer> generate(ServerPlayer player,ServerLevel level,Origin origin,ContractCatalog.Role role){
        return generate(player,level,origin,role,place->VillagePlacementService.ground(level,place));
    }
    /** @param ground what a predicted village place stands on; asked about one place after the other until one is land */
    public static List<Offer> generate(ServerPlayer player,ServerLevel level,Origin origin,ContractCatalog.Role role,Function<PredictedVillage,VillagePlacementService.Ground> ground){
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
                var target=select(player,level,origin,e.getValue(),rank,random,chosen.values(),ground);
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
            int rank,Random random,Collection<ContractInstance.Target> used,Function<PredictedVillage,VillagePlacementService.Ground> ground){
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
            // The rank is the range: exactly that ring of places, so the selector's distances don't count here. Whoever asks
            // in a region, whenever, gets the first place in that region's own order that isn't ocean. Whether a village stands there,
            // or anything exists there yet, is never asked. A second one in the same contract gets the next.
            case NEIGHBOR_VILLAGE,OTHER_VILLAGE->{
                ContractInstance.Target found=null;
                for(var v:VillagePlacementService.sitesInRing(level,origin.home(),rank)){
                    var q=v.targetBlockPos();var region=v.identity().region();
                    if(used.stream().anyMatch(t->t.x()==q.getX()&&t.z()==q.getZ()))continue;
                    var stands=ground.apply(v);
                    if(stands==VillagePlacementService.Ground.OCEAN)continue;
                    // A place that can't be told keeps its turn: the next one would be another destination than tomorrow's.
                    if(stands==VillagePlacementService.Ground.LAND)
                        found=new ContractInstance.Target(level.dimension().location().toString(),q.getX(),q.getY(),q.getZ(),null,region.x(),region.z(),s.profession());
                    break;
                }
                yield found;
            }
            case POTENTIAL_SETTLEMENT->{
                var candidates=VillagePlacementService.findPredictedVillages(level,pos,Math.min(5,rank+1),32,random.nextLong());
                ContractInstance.Target found=null;
                for(var v:candidates){
                    if(v.approxDistance()<lo||(hi>0&&v.approxDistance()>hi*(double)rank))continue;
                    var q=v.targetBlockPos();var region=v.identity().region();
                    if(used.stream().anyMatch(t->t.x()==q.getX()&&t.z()==q.getZ()))continue;
                    if(DeliveryContractStorage.of(player.server).hasFoundedSettlement(level.dimension().location()+":"+region.x()+":"+region.z())||
                        SettlementFounder.existingPostOrVillage(level,q))continue;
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
