package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.dispatcher.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.tags.StructureTags;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

import static io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;

public final class ContractService {
    private static final String TOKEN="DynamicContractsId", KIND="DynamicContractsKind", CLAIMED="DynamicContractsRewards";
    private ContractService(){}
    public static boolean hasActive(ServerPlayer p){return ContractStorage.of(p.server).journal().active(p.getUUID()).isPresent();}
    public static boolean accept(ServerPlayer p,ContractOffers.Offer offer){
        if(DeliveryContracts.hasActive(p))return false;
        var template=offer.plan();long now=p.server.overworld().getGameTime();
        var plan=new ContractInstance(template.id(),p.getUUID(),template.definition(),template.title(),now,now+offer.duration(),template.reward(),template.difficulty(),
            template.steps(),0,List.of(),Set.of(),template.scoring(),template.acceptedRank(),template.plannedDistance());
        var storage=ContractStorage.of(p.server);
        if(!storage.journal().accept(plan))return false;
        storage.setDirty();p.sendSystemMessage(Component.literal("Accepted: "+plan.title()));hud(p,plan);return true;
    }
    /** Contract-specific parcel and proof, neither interchangeable with ordinary items nor another player's token. */
    private static ItemStack token(ContractInstance i,String kind){
        ItemStack item=new ItemStack(kind.equals("proof")?Items.NAME_TAG:Items.PAPER);
        CompoundTag tag=new CompoundTag();tag.putUUID(TOKEN,i.id());tag.putString(KIND,kind);
        item.set(DataComponents.CUSTOM_DATA,CustomData.of(tag));
        item.set(DataComponents.CUSTOM_NAME,Component.literal(kind.equals("proof")?"Contract Proof":"Sealed Contract Parcel"));
        return item;
    }
    private static boolean match(ItemStack item,UUID id,String kind){
        if(item.isEmpty())return false;
        CompoundTag t=item.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag();
        return t.hasUUID(TOKEN)&&id.equals(t.getUUID(TOKEN))&&kind.equals(t.getString(KIND));
    }
    private static int tokenSlot(ServerPlayer p,UUID id,String kind){
        for(int i=0;i<p.getInventory().getContainerSize();i++)if(match(p.getInventory().getItem(i),id,kind))return i;
        return -1;
    }
    private static boolean inventorySpace(ServerPlayer p,ItemStack stack){
        int need=stack.getCount();
        for(ItemStack item:p.getInventory().items){
            if(item.isEmpty())need-=stack.getMaxStackSize();
            else if(ItemStack.isSameItemSameComponents(item,stack))need-=Math.max(0,item.getMaxStackSize()-item.getCount());
            if(need<=0)return true;
        }
        return false;
    }
    private static boolean grant(ServerPlayer p,ItemStack stack){
        if(!inventorySpace(p,stack))return false;
        p.getInventory().add(stack);return stack.isEmpty();
    }
    private static boolean takeResources(ServerPlayer p,String itemId,int count){
        var key=ResourceLocation.tryParse(itemId);
        if(key==null||!BuiltInRegistries.ITEM.containsKey(key))return false;
        Item item=BuiltInRegistries.ITEM.get(key);int has=0;
        for(ItemStack stack:p.getInventory().items)if(stack.is(item))has+=stack.getCount();
        if(has<count)return false;
        for(ItemStack stack:p.getInventory().items)if(stack.is(item)){int n=Math.min(count,stack.getCount());stack.shrink(n);count-=n;if(count==0)break;}
        p.getInventory().setChanged();return true;
    }
    private static boolean at(ServerPlayer p,ContractInstance.Target target,int radius){
        BlockPos pos=p.blockPosition();
        return target.reached(p.level().dimension().location().toString(),pos.getX(),pos.getZ(),radius);
    }
    /** Interaction is authoritative: exact UUID when a participant was resolved; no coordinate-only substitute. */
    public static boolean interact(ServerPlayer p,UUID participant,BlockPos pos){
        var s=ContractStorage.of(p.server);var i=s.journal().active(p.getUUID()).orElse(null);
        if(i==null||i.expired(p.server.overworld().getGameTime()))return false;
        var current=i.current();var step=current.step();var t=current.target();
        if(!t.dimension().equals(p.level().dimension().location().toString()))return false;
        if(t.participant()!=null&&!t.participant().equals(participant))return false;
        if(t.participant()==null)return false;
        if(p.distanceToSqr(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5)>64)return false;
        switch(step.action()){
            case TAKE_PARCEL->{
                if(tokenSlot(p,i.id(),"parcel")<0&&!grant(p,token(i,"parcel"))){p.sendSystemMessage(Component.literal("Make room for the parcel."));return true;}
            }
            case GIVE_PARCEL,RETURN_PROOF->{
                String kind=step.action()==Action.GIVE_PARCEL?"parcel":"proof";int slot=tokenSlot(p,i.id(),kind);
                if(slot<0){p.sendSystemMessage(Component.literal("Bring the contract's "+kind+"."));return true;}
                p.getInventory().getItem(slot).shrink(1);p.getInventory().setChanged();
            }
            case RESOURCE_TURN_IN->{
                if(!takeResources(p,step.item(),step.count())){p.sendSystemMessage(Component.literal("Bring "+step.count()+" "+step.item()+"."));return true;}
            }
            default->{return false;}
        }
        next(p,s,i,i.advance());return true;
    }
    private static void next(ServerPlayer p,ContractStorage s,ContractInstance was,ContractInstance next){
        if(!s.journal().replace(was,next,p.server.overworld().getGameTime(),p.getGameProfile().getName()))return;s.setDirty();
        if(next.complete()){p.sendSystemMessage(Component.literal("Contract complete: "+was.title()+" — score "+s.journal().scoreFor(was.id()).orElseThrow().score()));DeliveryContracts.clearHud(p);rewards(p,s);}
        else{p.sendSystemMessage(Component.literal(next.current().step().description()));hud(p,next);}
    }
    private static void hud(ServerPlayer p,ContractInstance i){
        var t=i.current().target();
        PacketDistributor.sendToPlayer(p,new DeliveryHudPayload(true,t.dimension(),t.x(),t.y(),t.z(),i.deadlineTick(),i.difficulty(),0,1,i.current().step().description()));
        p.sendSystemMessage(Component.literal(i.title()+" — "+i.current().step().description()));
    }
    /** Paid receipts are kept with the player's own persistent NBT and inventory.
     * Completed journal records are retained; if the player has not received one,
     * it remains payable on reconnect, never dropped on the ground. */
    public static void rewards(ServerPlayer p,ContractStorage storage){
        CompoundTag entityData=p.getPersistentData();
        CompoundTag persistent=entityData.getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG);
        CompoundTag claimed=persistent.getCompound(CLAIMED);
        for(var i:storage.journal().completed(p.getUUID())){
            String key=i.id().toString();if(claimed.getBoolean(key))continue;
            ItemStack reward=new ItemStack(Items.EMERALD,i.reward());
            if(!inventorySpace(p,reward))continue;
            int remaining=i.reward();
            while(remaining>0){int n=Math.min(remaining,new ItemStack(Items.EMERALD).getMaxStackSize());if(!grant(p,new ItemStack(Items.EMERALD,n)))throw new IllegalStateException("Prechecked reward space changed");remaining-=n;}
            claimed.putBoolean(key,true);persistent.put(CLAIMED,claimed);entityData.put(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG,persistent);
            p.sendSystemMessage(Component.literal("Reward: "+i.reward()+" emeralds. Rank "+storage.journal().rank(p.getUUID())));
        }
    }
    /** Legacy active rows have no instance UUID; derive a stable receipt from their original identity. */
    public static boolean payLegacyOnce(ServerPlayer p,DeliveryContract contract,int amount){
        if(!p.getUUID().equals(contract.playerId())||amount<1)return false;
        String key="legacy:"+UUID.nameUUIDFromBytes((contract.playerId()+":"+contract.sourceVillagerId()+":"+contract.acceptedAtTick()+":"+contract.destinationDimension()+":"+contract.destinationRegionX()+":"+contract.destinationRegionZ()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        CompoundTag data=p.getPersistentData(),persisted=data.getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG),receipts=persisted.getCompound(CLAIMED);
        if(receipts.getBoolean(key))return false;
        p.getInventory().placeItemBackInInventory(new ItemStack(Items.EMERALD,amount));
        receipts.putBoolean(key,true);persisted.put(CLAIMED,receipts);data.put(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG,persisted);return true;
    }
    public static void login(ServerPlayer p){var s=ContractStorage.of(p.server);s.journal().active(p.getUUID()).ifPresent(i->hud(p,i));rewards(p,s);}
    /** The normal server tick drives positional steps; physical transactions require an interaction. */
    public static void tick(ServerPlayer p,long now){
        var s=ContractStorage.of(p.server);rewards(p,s);
        var i=s.journal().active(p.getUUID()).orElse(null);if(i==null)return;
        if(i.expired(now)){if(s.journal().expire(i)){s.setDirty();DeliveryContracts.clearHud(p);p.sendSystemMessage(Component.literal("Contract expired."));}return;}
        var resolved=i.current();var step=resolved.step();var t=resolved.target();
        switch(step.action()){
            case REACH,CHECKPOINT->{if(at(p,t,step.radius()))next(p,s,i,i.advance());}
            case TAKE_PARCEL,GIVE_PARCEL,RETURN_PROOF->{if(t.participant()==null&&at(p,t,step.radius()))resolveParticipant(p,s,i);}
            case REWARD->next(p,s,i,i.advance());
            case RESOURCE_TURN_IN->{if(t.participant()==null&&at(p,t,step.radius())&&takeResources(p,step.item(),step.count()))next(p,s,i,i.advance());}
            case DEFEAT_GROUP->{if(i.allDefeated())next(p,s,i,i.advance());}
            case PLACE_POST->{
                if(at(p,t,step.radius())){
                    var old=new DeliveryContract(p.getUUID(),i.id(),t.dimension(),t.regionX(),t.regionZ(),t.x(),t.y(),t.z(),i.difficulty(),i.reward(),i.acceptedTick(),i.deadlineTick());
                    if(SettlementFounder.onSupplyArrival(p,old,DeliveryContractStorage.of(p.server)))next(p,s,i,i.advance());
                }
            }
            case SPAWN_ENCOUNTER->{if(at(p,t,step.radius()))spawn(p,s,i,resolved);}
            default->{}
        }
    }
    private static void resolveParticipant(ServerPlayer p,ContractStorage storage,ContractInstance instance){
        if(!(p.level() instanceof ServerLevel level))return;
        var resolved=instance.current();var t=resolved.target();
        var pos=new BlockPos(t.x(),t.y(),t.z());if(!level.hasChunkAt(pos))return;
        // The prediction is only a search anchor. A real village member, not an arbitrary nearby villager, is required.
        var candidates=level.getEntitiesOfClass(Villager.class,new AABB(pos.getX()-resolved.step().radius(),level.getMinBuildHeight(),pos.getZ()-resolved.step().radius(),pos.getX()+resolved.step().radius()+1,level.getMaxBuildHeight(),pos.getZ()+resolved.step().radius()+1),
            v->v.isAlive()&&t.reached(level.dimension().location().toString(),v.blockPosition().getX(),v.blockPosition().getZ(),resolved.step().radius())&&(level.isVillage(v.blockPosition())||level.structureManager().getStructureWithPieceAt(v.blockPosition(),StructureTags.VILLAGE).isValid())&&
            (t.profession().isEmpty()||BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString().equals(t.profession())));
        candidates.sort(Comparator.<Villager>comparingDouble(v->v.blockPosition().distSqr(pos)).thenComparing(v->v.getUUID().toString()));
        if(candidates.isEmpty())return;
        var v=candidates.getFirst();var q=v.blockPosition();var bound=instance.bindCurrent(v.getUUID(),q.getX(),q.getY(),q.getZ());
        if(storage.journal().bind(instance,bound)){storage.setDirty();hud(p,bound);}
    }
    private static void spawn(ServerPlayer p,ContractStorage s,ContractInstance i,ContractInstance.ResolvedStep resolved){
        if(!(p.level() instanceof ServerLevel level))return;
        var t=resolved.target();var step=resolved.step();var loc=ResourceLocation.tryParse(step.entity());
        if(loc==null||!BuiltInRegistries.ENTITY_TYPE.containsKey(loc))return;
        EntityType<?> type=BuiltInRegistries.ENTITY_TYPE.get(loc);List<Entity> entities=new ArrayList<>();
        for(int n=0;n<step.count();n++){
            int x=t.x()+((n%4)-2)*3,z=t.z()+((n/4)-2)*3;
            BlockPos column=new BlockPos(x,t.y(),z);if(!level.hasChunkAt(column))return;
            int y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
            BlockPos pos=new BlockPos(x,y,z);
            if(!level.getBlockState(pos).isAir()||!level.getBlockState(pos.above()).isAir())return;
            Entity e=type.create(level);if(!(e instanceof LivingEntity))return;
            e.moveTo(x+.5,y,z+.5,0,0);if(!level.noCollision(e))return;
            e.setUUID(UUID.nameUUIDFromBytes((i.id()+":encounter:"+n).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            Entity existing=level.getEntity(e.getUUID());if(existing!=null){if(!existing.getPersistentData().hasUUID(TOKEN)||!i.id().equals(existing.getPersistentData().getUUID(TOKEN)))return;entities.add(existing);continue;}
            e.getPersistentData().putUUID(TOKEN,i.id());e.setCustomName(Component.literal("Contract target"));e.setCustomNameVisible(true);
            if(e instanceof Mob mob)mob.setPersistenceRequired();entities.add(e);
        }
        // All locations and actors validated before committing the exact group identity.
        var next=i.encounter(entities.stream().map(Entity::getUUID).toList());
        List<Entity> added=new ArrayList<>();
        for(Entity e:entities){if(level.getEntity(e.getUUID())==e)continue;if(!level.addFreshEntity(e)){added.forEach(Entity::discard);return;}added.add(e);}
        if(!s.journal().replace(i,next)){added.forEach(Entity::discard);return;}s.setDirty();hud(p,next);
    }
    /** Last marked group member drops exactly one tagged proof; ordinary unrelated mob deaths cannot advance. */
    public static void onDrops(LivingDropsEvent event){
        LivingEntity entity=event.getEntity();if(!(entity.level() instanceof ServerLevel level))return;
        CompoundTag tag=entity.getPersistentData();if(!tag.hasUUID(TOKEN))return;
        ContractStorage storage=ContractStorage.of(level.getServer());UUID id=tag.getUUID(TOKEN);
        for(ContractInstance i:storage.journal().allActive())if(i.id().equals(id)&&i.spawned().contains(entity.getUUID())){
            ContractInstance next=i.defeat(entity.getUUID());if(next==i)return;
            if(storage.journal().replace(i,next)){
                storage.setDirty();
                if(next.allDefeated())event.getDrops().add(new ItemEntity(level,entity.getX(),entity.getY(),entity.getZ(),token(i,"proof")));
            }
            return;
        }
    }
}
