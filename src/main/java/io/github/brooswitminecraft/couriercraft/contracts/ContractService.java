package io.github.brooswitminecraft.couriercraft.contracts;

import io.github.brooswitminecraft.couriercraft.dispatcher.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.Direction;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.Difficulty;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

import static io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;

public final class ContractService {
    static final String TOKEN="DynamicContractsId", KIND="DynamicContractsKind";
    private static final String CLAIMED="DynamicContractsRewards", REPLACED="DynamicContractsProofReplaced", REPLACED_GROUPS="DynamicContractsProofsReplaced";
    /** Columns around a wanted spot, nearest first. */
    private static final int SEARCH=EncounterLayout.SEARCH,NEARER=32;
    private static final List<int[]> NEAR=new ArrayList<>();
    static{
        for(int x=-SEARCH;x<=SEARCH;x++)for(int z=-SEARCH;z<=SEARCH;z++)NEAR.add(new int[]{x,z});
        NEAR.sort(Comparator.comparingInt(o->o[0]*o[0]+o[1]*o[1]));
    }
    private ContractService(){}
    public static boolean hasActive(ServerPlayer p){return ContractStorage.of(p.server).journal().hasActive(p.getUUID());}
    public static boolean accept(ServerPlayer p,ContractOffers.Offer offer){
        if(DeliveryContracts.hasActive(p))return false;
        var template=offer.plan();long now=p.server.overworld().getGameTime();
        var plan=template.accepted(p.getUUID(),now,offer.duration());
        var storage=ContractStorage.of(p.server);
        if(!storage.journal().accept(plan))return false;
        storage.setDirty();p.sendSystemMessage(Component.literal("Accepted: "+plan.title()));hud(p,plan);also(p,plan);return true;
    }
    /** Contract-specific parcel and proof, neither interchangeable with ordinary items nor another player's token. */
    private static ItemStack token(ContractInstance i,String kind){
        ItemStack item=new ItemStack(kind.startsWith("proof")?Items.NAME_TAG:Items.PAPER);
        CompoundTag tag=new CompoundTag();tag.putUUID(TOKEN,i.id());tag.putString(KIND,kind);
        item.set(DataComponents.CUSTOM_DATA,CustomData.of(tag));
        item.set(DataComponents.CUSTOM_NAME,Component.literal(kind.startsWith("proof")?"Contract Proof":"Sealed Contract Parcel"));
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
    static boolean at(ServerPlayer p,ContractInstance.Target target,int radius){
        BlockPos pos=p.blockPosition();
        return target.reached(p.level().dimension().location().toString(),pos.getX(),pos.getZ(),radius);
    }
    /** Interaction is authoritative: exact UUID when a participant was resolved; no coordinate-only substitute. */
    public static boolean interact(ServerPlayer p,UUID participant,BlockPos pos){
        var s=ContractStorage.of(p.server);var i=s.journal().active(p.getUUID()).orElse(null);
        if(i==null||i.expired(p.server.overworld().getGameTime()))return false;
        if(p.distanceToSqr(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5)>64)return false;
        // The same villager may be asked for by several open objectives: the first that can be done now is, or else the first says what is missing.
        String missing=null;
        for(int n:i.open()){
            var t=i.steps().get(n).target();
            if(!t.dimension().equals(p.level().dimension().location().toString())||!participant.equals(t.participant())||i.late(n,p.server.overworld().getGameTime()))continue;
            String answer=hand(p,i,n);
            if(HANDED.equals(answer)){next(p,s,i,i.finish(n,p.server.overworld().getGameTime()));return true;}
            if(missing==null)missing=answer;
        }
        if(Escorts.interact(p,s,i,participant))return true;
        if(missing==null)return false;
        p.sendSystemMessage(Component.literal(missing));return true;
    }
    private static final String HANDED="";
    /** What a parcel is known by. In a quest each belongs to the objective that gave it out. */
    private static String parcel(ContractInstance i,int n){
        if(i.quest()==null)return "parcel";
        var node=i.quest().nodes().get(n);return "parcel:"+(i.steps().get(n).step().action()==Action.TAKE_PARCEL?node.name():node.of());
    }
    /** What a proof is known by. In a quest each belongs to the encounter whose group dropped it. */
    private static String proof(ContractInstance i,int at){return i.quest()==null?"proof":"proof:"+i.quest().nodes().get(at).name();}
    /** Hands over what an open step asks for. Returns HANDED, what is missing, or null if the step isn't about handing anything over. */
    private static String hand(ServerPlayer p,ContractInstance i,int n){
        var step=i.steps().get(n).step();
        switch(step.action()){
            case TAKE_PARCEL->{
                String kind=parcel(i,n);
                if(tokenSlot(p,i.id(),kind)<0&&!grant(p,token(i,kind)))return "Make room for the parcel.";
            }
            case GIVE_PARCEL,RETURN_PROOF->{
                boolean proof=step.action()==Action.RETURN_PROOF;int group=proof?i.group(n):-1;String kind=proof?proof(i,group):parcel(i,n);int slot=tokenSlot(p,i.id(),kind);
                if(slot<0){
                    var site=group>=0&&!proofReplaced(p,i,group)?i.steps().get(group):null;
                    return "Bring the contract's "+(proof?"proof":"parcel")+"."+(site==null?"":" If it is gone for good, go back to the marked site at "+site.target().x()+", "+site.target().z()+". You can get one replacement there.");
                }
                p.getInventory().getItem(slot).shrink(1);p.getInventory().setChanged();
            }
            case RESOURCE_TURN_IN->{
                if(!takeResources(p,step.item(),step.count()))return "Bring "+step.count()+" "+step.item()+".";
            }
            default->{return null;}
        }
        return HANDED;
    }
    static void next(ServerPlayer p,ContractStorage s,ContractInstance was,ContractInstance next){
        if(next.failed()){end(p.server,s,was,next);return;}
        if(!s.journal().replace(was,next,p.server.overworld().getGameTime(),p.getGameProfile().getName()))return;s.setDirty();
        if(next.complete()){p.sendSystemMessage(Component.literal("Contract complete: "+was.title()+" — score "+s.journal().scoreFor(was.id()).orElseThrow().score()));DeliveryContracts.clearHud(p);over(p.server,p,s,next);rewards(p,s);}
        else{if(next.quest()==null)p.sendSystemMessage(Component.literal(next.current().step().description()));hud(p,next);also(p,next);}
    }
    /** The contract can't go on. This can happen while its player is away, who is then told at the next login. */
    static void end(MinecraftServer server,ContractStorage s,ContractInstance was,ContractInstance next){
        if(!s.journal().fail(was,next))return;
        ServerPlayer p=server.getPlayerList().getPlayer(was.player());
        String news=(next.blameless()?"Contract over: ":"Contract failed: ")+was.title()+" — "+next.failure();
        if(p==null)s.journal().tell(was.player(),news);
        s.setDirty();
        if(p!=null&&s.journal().active(was.player()).isEmpty())DeliveryContracts.clearHud(p);
        over(server,p,s,next);
        if(p!=null)p.sendSystemMessage(Component.literal(news));
    }
    /** Names the other open objectives of a quest; the first one is on the HUD. */
    private static void also(ServerPlayer p,ContractInstance i){
        if(i.quest()==null)return;
        String choice=i.quest().nodes().get(i.cursor()).choice();
        for(int n:i.open())if(n!=i.cursor()){
            boolean instead=!choice.isEmpty()&&choice.equals(i.quest().nodes().get(n).choice());
            p.sendSystemMessage(Component.literal((instead?"Or: ":"Also: ")+i.steps().get(n).step().description()));
        }
    }
    static void hud(ServerPlayer p,ContractInstance i){
        var t=i.marker(i.cursor());
        PacketDistributor.sendToPlayer(p,new DeliveryHudPayload(true,t.dimension(),t.x(),t.y(),t.z(),i.deadlineTick(),i.difficulty(),0,1,i.current().step().description()));
        io.github.brooswitminecraft.couriercraft.map.ContractMarksPayload.sync(p);
        p.sendSystemMessage(Component.literal(i.title()+" — "+i.current().step().description()));
    }
    /** Moves the mark without a word: whoever it stands for has moved. */
    static void mark(ServerPlayer p,ContractInstance i){
        var t=i.marker(i.cursor());
        PacketDistributor.sendToPlayer(p,new DeliveryHudPayload(true,t.dimension(),t.x(),t.y(),t.z(),i.deadlineTick(),i.difficulty(),0,1,i.current().step().description()));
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
    public static void login(ServerPlayer p){
        var s=ContractStorage.of(p.server);
        for(String news:s.journal().told(p.getUUID())){s.setDirty();p.sendSystemMessage(Component.literal(news));}
        if(!resume(p,s))s.journal().active(p.getUUID()).ifPresent(i->{hud(p,i);also(p,i);});rewards(p,s);
    }
    private static boolean resume(ServerPlayer p,ContractStorage s){
        var back=s.journal().resume(p.getUUID());back.ifPresent(i->{p.sendSystemMessage(Component.literal("Your earlier contract goes on: "+i.title()));hud(p,i);also(p,i);});return back.isPresent();
    }
    /** The normal server tick drives positional steps; physical transactions require an interaction. */
    public static void tick(ServerPlayer p,long now){
        var s=ContractStorage.of(p.server);rewards(p,s);resume(p,s);tidy(p,s);
        var i=s.journal().active(p.getUUID()).orElse(null);if(i==null)return;
        if(i.expired(now)){if(s.journal().expire(i)){s.setDirty();DeliveryContracts.clearHud(p);over(p.server,p,s,i);p.sendSystemMessage(Component.literal("Contract expired."));}return;}
        for(int n:i.open()){
            var here=s.journal().active(p.getUUID()).filter(a->a.id().equals(i.id())).orElse(null);if(here==null)return;
            if(!here.open().contains(n))continue; // closed by the choice made just before
            if(here.late(n,now)){
                var missed=here.fail(n,now);
                if(!missed.failed())p.sendSystemMessage(Component.literal("Too late: "+here.steps().get(n).step().description()));
                next(p,s,here,missed);
            }else tick(p,s,here,n,now);
        }
    }
    private static void tick(ServerPlayer p,ContractStorage s,ContractInstance i,int n,long now){
        var resolved=i.steps().get(n);var step=resolved.step();var t=resolved.target();
        switch(step.action()){
            case REACH,CHECKPOINT->{if(at(p,t,step.radius()))next(p,s,i,i.finish(n,now));}
            case TAKE_PARCEL,GIVE_PARCEL,RETURN_PROOF->{
                if(step.action()==Action.RETURN_PROOF)replaceProof(p,i,i.group(n));
                if(t.participant()==null&&at(p,t,step.radius()))resolveParticipant(p,s,i,n);
            }
            case REWARD->{if(Escorts.readyForReward(p.server,i))next(p,s,i,i.finish(n,now));}
            case RESOURCE_TURN_IN->{if(t.participant()==null&&at(p,t,step.radius())&&takeResources(p,step.item(),step.count()))next(p,s,i,i.finish(n,now));}
            case DEFEAT_GROUP->{if(i.allDefeated(i.group(n)))next(p,s,i,i.finish(n,now));}
            case PLACE_POST->{
                if(at(p,t,step.radius())){
                    var old=new DeliveryContract(p.getUUID(),i.id(),t.dimension(),t.regionX(),t.regionZ(),t.x(),t.y(),t.z(),i.difficulty(),i.reward(),i.acceptedTick(),i.deadlineTick());
                    if(SettlementFounder.onSupplyArrival(p,old,DeliveryContractStorage.of(p.server)))next(p,s,i,i.finish(n,now));
                }
            }
            case ESCORT->Escorts.tick(p,s,i,n,now);
            case SPAWN_ENCOUNTER->{if(at(p,t,step.radius()))spawn(p,s,i,n,now);}
            default->{}
        }
    }
    /** However a contract ended, what it brought into the world goes with it: see {@link Leftovers}. */
    private static void over(MinecraftServer server,ServerPlayer p,ContractStorage s,ContractInstance i){Leftovers.over(server,s,i);if(p!=null)tidy(p,s);}
    static boolean running(ContractStorage s,UUID id){return s.journal().allActive().stream().anyMatch(i->i.id().equals(id));}
    /** Parcels and proofs of contracts that are over have no use left. */
    private static void tidy(ServerPlayer p,ContractStorage s){
        for(int slot=0;slot<p.getInventory().getContainerSize();slot++){
            var data=p.getInventory().getItem(slot).get(DataComponents.CUSTOM_DATA);
            if(data==null||!data.contains(TOKEN))continue;
            CompoundTag tag=data.copyTag();
            if(tag.hasUUID(TOKEN)&&!running(s,tag.getUUID(TOKEN)))p.getInventory().setItem(slot,ItemStack.EMPTY);
        }
    }
    private static CompoundTag kept(ServerPlayer p){return p.getPersistentData().getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG);}
    private static boolean proofReplaced(ServerPlayer p,ContractInstance i,int group){
        CompoundTag persistent=kept(p);
        if(i.quest()==null)return persistent.hasUUID(REPLACED)&&i.id().equals(persistent.getUUID(REPLACED));
        CompoundTag groups=persistent.getCompound(REPLACED_GROUPS);
        return groups.hasUUID(TOKEN)&&i.id().equals(groups.getUUID(TOKEN))&&groups.getCompound(KIND).getBoolean(i.quest().nodes().get(group).name());
    }
    private static boolean holdsProof(ServerPlayer p,ContractInstance i,String kind){
        return tokenSlot(p,i.id(),kind)>=0||match(p.containerMenu.getCarried(),i.id(),kind)||p.containerMenu.slots.stream().anyMatch(slot->match(slot.getItem(),i.id(),kind));
    }
    /** A dropped proof can despawn, burn or fall out of the world. The kills are on record, so its owner gets one more
     * at the marked site: once for each group, never while the dropped one still lies there, and only into the inventory.
     * The receipt is kept with that inventory, as rewards are, so neither can be saved without the other. */
    private static void replaceProof(ServerPlayer p,ContractInstance i,int group){
        if(group<0)return;
        var site=i.steps().get(group);String kind=proof(i,group);
        if(!i.allDefeated(group)||!at(p,site.target(),site.step().radius())||proofReplaced(p,i,group)||holdsProof(p,i,kind)||p.serverLevel().getEntity(i.proof(group))!=null)return;
        if(!grant(p,token(i,kind))){p.displayClientMessage(Component.literal("Make room for the contract's proof."),true);return;}
        CompoundTag entityData=p.getPersistentData(),persistent=kept(p);
        if(i.quest()==null)persistent.putUUID(REPLACED,i.id());
        else{
            CompoundTag groups=persistent.getCompound(REPLACED_GROUPS);
            if(!groups.hasUUID(TOKEN)||!i.id().equals(groups.getUUID(TOKEN))){groups=new CompoundTag();groups.putUUID(TOKEN,i.id());}
            CompoundTag names=groups.getCompound(KIND);names.putBoolean(i.quest().nodes().get(group).name(),true);
            groups.put(KIND,names);persistent.put(REPLACED_GROUPS,groups);
        }
        entityData.put(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG,persistent);
        p.sendSystemMessage(Component.literal("The first proof is gone. This is the only replacement for it."));
    }
    private static void resolveParticipant(ServerPlayer p,ContractStorage storage,ContractInstance instance,int n){
        if(!(p.level() instanceof ServerLevel level))return;
        var resolved=instance.steps().get(n);var v=member(level,resolved.target(),resolved.step().radius());if(v==null)return;
        var q=v.blockPosition();var bound=instance.bind(n,v.getUUID(),q.getX(),q.getY(),q.getZ());
        if(storage.journal().bind(instance,bound)){storage.setDirty();hud(p,bound);}
    }
    /** The villager of the village at a predicted place who is nearest to it, or null. */
    static Villager member(ServerLevel level,ContractInstance.Target t,int radius){
        var pos=new BlockPos(t.x(),t.y(),t.z());if(!level.hasChunkAt(pos))return null;
        // The prediction is only a search anchor. A real village member, not an arbitrary nearby villager, is required.
        var candidates=level.getEntitiesOfClass(Villager.class,new AABB(pos.getX()-radius,level.getMinBuildHeight(),pos.getZ()-radius,pos.getX()+radius+1,level.getMaxBuildHeight(),pos.getZ()+radius+1),
            v->v.isAlive()&&t.reached(level.dimension().location().toString(),v.blockPosition().getX(),v.blockPosition().getZ(),radius)&&(level.isVillage(v.blockPosition())||level.structureManager().getStructureWithPieceAt(v.blockPosition(),StructureTags.VILLAGE).isValid())&&
            (t.profession().isEmpty()||BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString().equals(t.profession())));
        candidates.sort(Comparator.<Villager>comparingDouble(v->v.blockPosition().distSqr(pos)).thenComparing(v->v.getUUID().toString()));
        return candidates.isEmpty()?null:candidates.getFirst();
    }
    private static void spawn(ServerPlayer p,ContractStorage s,ContractInstance i,int at,long now){
        if(!(p.level() instanceof ServerLevel level)||level.getDifficulty()==Difficulty.PEACEFUL)return;
        var resolved=i.steps().get(at);var t=resolved.target();var step=resolved.step();var loc=ResourceLocation.tryParse(step.entity());
        if(loc==null||!BuiltInRegistries.ENTITY_TYPE.containsKey(loc))return;
        EntityType<?> type=BuiltInRegistries.ENTITY_TYPE.get(loc);List<Entity> entities=new ArrayList<>();
        int reach=EncounterLayout.REACH;if(!level.hasChunksAt(t.x()-reach,t.z()-reach,t.x()+reach,t.z()+reach))return;
        // Members that an interrupted earlier try left behind keep their places; nobody new is put on top of them.
        List<BlockPos> taken=new ArrayList<>();
        for(UUID other:i.spawned()){Entity there=level.getEntity(other);if(there!=null)taken.add(there.blockPosition());}
        for(int n=0;n<step.count();n++){Entity there=level.getEntity(i.member(at,n));if(there!=null)taken.add(there.blockPosition());}
        for(int n=0;n<step.count();n++){
            int x=t.x()+EncounterLayout.dx(n),z=t.z()+EncounterLayout.dz(n);
            Entity e=type.create(level);if(!(e instanceof LivingEntity))return;
            e.setUUID(i.member(at,n));
            Entity existing=level.getEntity(e.getUUID());if(existing!=null){if(!existing.getPersistentData().hasUUID(TOKEN)||!i.id().equals(existing.getPersistentData().getUUID(TOKEN)))return;entities.add(existing);continue;}
            if(!stand(level,e,x,z,taken)){
                s.journal().nearer(i,at,NEARER).ifPresent(moved->{s.setDirty();p.sendSystemMessage(Component.literal("No dry ground here. The marked group is nearer to the way back."));hud(p,moved);});
                return;
            }
            e.getPersistentData().putUUID(TOKEN,i.id());e.setCustomName(Component.literal(Leftovers.NAME));e.setCustomNameVisible(true);
            if(e instanceof Mob mob){
                mob.setPersistenceRequired();mob.setCanPickUpLoot(false);
                if(type.is(EntityTypeTags.UNDEAD)){
                    // Daylight must not finish the job: any cap keeps the undead from burning. It never wears out or drops.
                    mob.setItemSlot(EquipmentSlot.HEAD,Leftovers.cap(i.id()));mob.setDropChance(EquipmentSlot.HEAD,0);
                }
            }
            entities.add(e);
        }
        // All locations and actors validated before committing the exact group identity.
        var next=i.encounter(at,entities.stream().map(Entity::getUUID).toList(),now);
        if(next.failed()){next(p,s,i,next);return;} // the data ends here, so nobody has to come
        List<Entity> added=new ArrayList<>();
        for(Entity e:entities){if(level.getEntity(e.getUUID())==e)continue;if(!level.addFreshEntity(e)){added.forEach(Entity::discard);return;}added.add(e);}
        if(!s.journal().replace(i,next)){added.forEach(Entity::discard);return;}s.setDirty();hud(p,next);also(p,next);
    }
    /** Put the actor on the nearest dry, safe place to a wanted spot. Plants, snow and thin layers on natural ground are no obstacle. */
    private static boolean stand(ServerLevel level,Entity e,int wantX,int wantZ,List<BlockPos> taken){
        for(int[] o:NEAR){
            int x=wantX+o[0],z=wantZ+o[1],y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
            BlockPos pos=new BlockPos(x,y,z);
            if(y<=level.getMinBuildHeight()||!level.getWorldBorder().isWithinBounds(pos)||taken.stream().anyMatch(q->Math.abs(q.getX()-pos.getX())<2&&Math.abs(q.getZ()-pos.getZ())<2))continue;
            var in=level.getBlockState(pos);var under=level.getBlockState(pos.below());
            if(!in.getFluidState().isEmpty()||!level.getFluidState(pos.above()).isEmpty()||!under.getFluidState().isEmpty()||e.getType().isBlockDangerous(in)||e.getType().isBlockDangerous(under))continue;
            var shape=in.getCollisionShape(level,pos);
            e.moveTo(x+.5,y+(shape.isEmpty()?0:shape.max(Direction.Axis.Y)),z+.5,0,0);
            if(!level.noCollision(e))continue;
            taken.add(pos);return true;
        }
        return false;
    }
    /** A marked zombie that turns into a drowned would be a new entity that no contract knows. */
    public static void onConversion(LivingConversionEvent.Pre event){
        if(event.getEntity().getPersistentData().hasUUID(TOKEN))event.setCanceled(true);
    }
    /** Last marked group member drops exactly one tagged proof; ordinary unrelated mob deaths cannot advance. */
    public static void onDrops(LivingDropsEvent event){
        LivingEntity entity=event.getEntity();if(!(entity.level() instanceof ServerLevel level))return;
        CompoundTag tag=entity.getPersistentData();if(!tag.hasUUID(TOKEN))return;
        ContractStorage storage=ContractStorage.of(level.getServer());UUID id=tag.getUUID(TOKEN);
        for(ContractInstance i:storage.journal().allActive())if(i.id().equals(id)&&i.groupOf(entity.getUUID())>=0){
            int group=i.groupOf(entity.getUUID());ContractInstance next=i.defeat(entity.getUUID());if(next==i)return;
            if(storage.journal().replace(i,next)){
                storage.setDirty();
                if(next.allDefeated(group)&&next.wantsProof(group)){
                    ItemEntity proof=new ItemEntity(level,entity.getX(),entity.getY(),entity.getZ(),token(i,proof(i,group)));
                    proof.setUUID(i.proof(group));event.getDrops().add(proof);
                }
            }
            return;
        }
    }
}
