package io.github.brooswitminecraft.couriercraft.dispatcher;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

import java.util.UUID;

/**
 * MINECRAFT-196 AC: a jobless villager next to the new {@link DispatcherBlocks#DISPATCH_BOARD}
 * takes the {@code dispatcher} profession, and right-clicking that villager opens the offers UI.
 *
 * <p>Both tests run against {@code data/dynamicvehicles/structure/dispatch_profession.nbt}, a
 * flat 5x5x5 platform with a 2-block-thick grass floor (y=0..1) and air above (y=2..4) &mdash;
 * the thick floor is slack for GameTest's own "northwest corner" vs. structure-block-position
 * bookkeeping (empirically, a single-layer floor left entities standing one layer too low and
 * suffocating; see this PR's history). Everything here is placed/spawned at local y=2, i.e. the
 * first air layer above the floor. {@code ci.yml}'s "Run GameTests" step runs
 * {@code ./gradlew runGameTestServer}, which registers this class via the
 * {@code @GameTestHolder} annotation below (NeoForge's ASM mod-file scan finds it; there is no
 * separate manual {@code RegisterGameTestsEvent} listener in {@code DynamicVehiclesMod}, which
 * would only add the same methods a second time) and exits non-zero on any required test
 * failure (see {@code GameTestServer#onServerExit}), so a regression here fails the build.
 */
@GameTestHolder(io.github.brooswitminecraft.couriercraft.CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class DispatcherGameTests {
    private DispatcherGameTests() {}

    /** By day: villagers walk to a new job at any time but the night, and this one may have strolled off before it noticed the board. See the next test. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "joblessVillagerNextToDispatchBoardBecomesDispatcher", timeoutTicks = 600)
    public static void joblessVillagerNextToDispatchBoardBecomesDispatcher(GameTestHelper helper) {
        helper.getLevel().setDayTime(6000);
        helper.setBlock(new BlockPos(2, 2, 2), DispatcherBlocks.DISPATCH_BOARD.get());
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(2, 2, 3));
        villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.NONE));

        helper.succeedWhen(() -> {
            helper.assertTrue(villager.getVillagerData().getProfession() == DispatcherProfession.DISPATCHER.get(),
                    "villager next to the dispatch board never took the dispatcher profession: " + mind(helper, villager));
        });
    }
    /** At night a villager more than two blocks from the board has the job in mind and stays where it is. The game does that, not this mod. In the morning it goes. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aVillagerAwayFromTheBoardStartsWorkInTheMorning", timeoutTicks = 1200)
    public static void aVillagerAwayFromTheBoardStartsWorkInTheMorning(GameTestHelper helper) {
        helper.getLevel().setDayTime(18000);
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(0, 2, 0));
        villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.NONE));
        BlockPos board = new BlockPos(4, 2, 4);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(villager.getBrain().isActive(Activity.REST), "not resting: " + mind(helper, villager))).thenExecute(() -> {
            villager.moveTo(helper.absolutePos(new BlockPos(0, 2, 0)).getBottomCenter());
            helper.setBlock(board, DispatcherBlocks.DISPATCH_BOARD.get());
        }).thenWaitUntil(() -> helper.assertTrue(villager.getBrain().hasMemoryValue(MemoryModuleType.POTENTIAL_JOB_SITE), "the board wasn't noticed: " + mind(helper, villager)))
                .thenIdle(200).thenExecute(() -> {
            helper.assertTrue(villager.getVillagerData().getProfession() == VillagerProfession.NONE && !helper.absolutePos(board).closerToCenterThan(villager.position(), 2),
                    "went to work at night: " + mind(helper, villager));
            helper.getLevel().setDayTime(30000);
        }).thenWaitUntil(() -> helper.assertTrue(villager.getVillagerData().getProfession() == DispatcherProfession.DISPATCHER.get(), "not at work by day: " + mind(helper, villager)))
                .thenSucceed();
    }
    private static String mind(GameTestHelper helper, Villager villager) {
        var brain = villager.getBrain();
        return "time " + helper.getLevel().getDayTime() % 24000 + ", " + brain.getActiveNonCoreActivity().map(Object::toString).orElse("idle mind") + ", at " + helper.relativeVec(villager.position())
                + ", new job " + brain.getMemory(MemoryModuleType.POTENTIAL_JOB_SITE) + ", job " + brain.getMemory(MemoryModuleType.JOB_SITE);
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession")
    public static void rightClickingADispatcherOpensTheOffersMenu(GameTestHelper helper) {
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(2, 2, 2));
        villager.setVillagerData(villager.getVillagerData().setProfession(DispatcherProfession.DISPATCHER.get()));
        ServerPlayer player = GameTestMockPlayers.create(helper);
        player.moveTo(helper.absolutePos(new BlockPos(2, 2, 3)).getCenter());

        // makeMockServerPlayerInLevel()'s connection never ran the real client's mod-channel
        // negotiation handshake, so NeoForge's NetworkRegistry#checkPacket would otherwise
        // refuse to send the "advanced_open_screen" payload player.openMenu(...) needs for a
        // menu with extra client data (see createMenu's extraDataWriter) — it only lets through
        // vanilla payloads and payloads the connection has declared support for. Declaring this
        // one as an ad-hoc channel (the same fallback NetworkRegistry itself documents for
        // "additional channels through c:register") is the test-only equivalent of that
        // negotiation actually having happened.
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection())
                .add(ResourceLocation.fromNamespaceAndPath("neoforge", "advanced_open_screen"));

        var event = new PlayerInteractEvent.EntityInteract(player, InteractionHand.MAIN_HAND, villager);
        DispatcherInteractionHandler.onEntityInteract(event);

        helper.assertTrue(event.isCanceled(), "right-clicking a dispatcher should intercept vanilla's own villager interaction");
        helper.assertTrue(player.containerMenu instanceof io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu, "right-clicking a dispatcher should open the offers menu");
        helper.succeed();
    }

    /** MINECRAFT-323 AC1/AC2: right-clicking the board itself opens the same offers menu, as a fixed level-one dispatch source. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession")
    public static void rightClickingTheDispatchBoardOpensTheOffersMenu(GameTestHelper helper) {
        BlockPos boardPos = new BlockPos(2, 2, 2);
        helper.setBlock(boardPos, DispatcherBlocks.DISPATCH_BOARD.get());

        ServerPlayer player = GameTestMockPlayers.create(helper);
        player.moveTo(helper.absolutePos(new BlockPos(2, 2, 3)).getCenter());

        // Same ad-hoc channel declaration rightClickingADispatcherOpensTheOffersMenu needs above -
        // player.openMenu(...) sends "advanced_open_screen" for a menu with extra client data.
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection())
                .add(ResourceLocation.fromNamespaceAndPath("neoforge", "advanced_open_screen"));

        BlockPos absoluteBoardPos = helper.absolutePos(boardPos);
        BlockState boardState = helper.getBlockState(boardPos);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBoardPos), Direction.UP, absoluteBoardPos, false);

        InteractionResult result = DispatcherBlocks.DISPATCH_BOARD.get()
                .useWithoutItem(boardState, helper.getLevel(), absoluteBoardPos, player, hit);

        helper.assertTrue(result == InteractionResult.CONSUME, "right-clicking the board should consume the interaction");
        helper.assertTrue(player.containerMenu instanceof io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu, "right-clicking the board should open the offers menu");
        helper.succeed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession")
    public static void genericParcelPersistsAndPaysOnce(GameTestHelper helper) {
        var level=helper.getLevel();var player=GameTestMockPlayers.create(helper);
        BlockPos pos=helper.absolutePos(new BlockPos(2,2,2));player.moveTo(pos.getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles","delivery_hud"));
        var defs=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts();
        helper.assertTrue(defs.keySet().stream().filter(id->id.startsWith("dynamiccontracts:")).count()==8,"all eight bundled definitions must be loaded");
        var d=defs.get("dynamiccontracts:local_courier");UUID issuer=UUID.randomUUID(),recipient=UUID.randomUUID();
        var source=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),issuer,0,0);
        var dest=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),recipient,0,0);
        long now=level.getServer().overworld().getGameTime();var inst=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,java.util.Map.of("source",source,"recipient",dest),now,1);
        var offer=new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer(inst,0,d.description(),d.deadlineTicks());
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.accept(player,offer),"accept rejected");
        helper.assertFalse(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,recipient,pos),"wrong participant accepted");
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,issuer,pos),"pickup rejected");
        helper.assertFalse(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,issuer,pos),"duplicate pickup accepted");
        var storage=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer());
        var reopened=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.load(storage.save(new net.minecraft.nbt.CompoundTag(),level.registryAccess()),level.registryAccess());
        helper.assertTrue(reopened.journal().active(player.getUUID()).equals(storage.journal().active(player.getUUID())),"active parcel state did not survive save");
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,recipient,pos),"delivery rejected");
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.rewards(player,storage);
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.rewards(player,storage);
        int count=player.getInventory().items.stream().filter(x->x.is(net.minecraft.world.item.Items.EMERALD)).mapToInt(net.minecraft.world.item.ItemStack::getCount).sum();
        helper.assertTrue(count==inst.reward(),"reward not exactly once: "+count);
        helper.assertTrue(storage.journal().completed(player.getUUID()).size()==1,"completion not exactly once");helper.succeed();
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession",timeoutTicks=200)
    public static void regionalCourierBindsActualVillageRecipient(GameTestHelper helper){
        var level=helper.getLevel();var player=GameTestMockPlayers.create(helper);var pos=helper.absolutePos(new BlockPos(2,2,2));player.moveTo(pos.getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles","delivery_hud"));
        var right=helper.spawn(EntityType.VILLAGER,new BlockPos(2,2,3));right.setVillagerData(right.getVillagerData().setProfession(VillagerProfession.LIBRARIAN));
        var wrong=helper.spawn(EntityType.VILLAGER,new BlockPos(3,2,3));wrong.setVillagerData(wrong.getVillagerData().setProfession(VillagerProfession.FARMER));
        var work=helper.absolutePos(new BlockPos(1,2,2));helper.setBlock(new BlockPos(1,2,2),net.minecraft.world.level.block.Blocks.LECTERN);
        // Real occupied village POI, not a fake resolver. The physical lectern exists in the fixture.
        var type=level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.POINT_OF_INTEREST_TYPE).getHolderOrThrow(net.minecraft.world.entity.ai.village.poi.PoiTypes.LIBRARIAN);
        if(level.getPoiManager().getType(work).isEmpty())level.getPoiManager().add(work,type);
        level.getPoiManager().take(h->h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.LIBRARIAN),(h,q)->q.equals(work),work,2);
        var d=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts().get("dynamiccontracts:neighbor_courier");
        UUID issuer=UUID.randomUUID();var origin=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),issuer,0,0);
        var destination=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),null,1,1,"minecraft:librarian");
        long now=level.getServer().overworld().getGameTime();var i=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,java.util.Map.of("source",origin,"recipient",destination),now,2);
        var offer=new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer(i,0,d.description(),d.deadlineTicks());
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.accept(player,offer),"accept");
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,issuer,pos),"pickup");
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        helper.assertFalse(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,wrong.getUUID(),wrong.blockPosition()),"unbound recipient accepted");
        helper.succeedWhen(()->{
            helper.assertTrue(level.isVillage(work),"occupied lectern must establish village");
            io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
            var store=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer());var bound=store.journal().active(player.getUUID()).orElseThrow();
            helper.assertTrue(right.getUUID().equals(bound.current().target().participant()),"correct profession not bound");
            var loaded=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.load(store.save(new net.minecraft.nbt.CompoundTag(),level.registryAccess()),level.registryAccess());
            helper.assertTrue(loaded.journal().active(player.getUUID()).orElseThrow().equals(bound),"bound participant lost on save");
            helper.assertFalse(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,wrong.getUUID(),wrong.blockPosition()),"wrong villager accepted");
            helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,right.getUUID(),right.blockPosition()),"bound villager refused");
            io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
            helper.assertTrue(store.journal().completed(player.getUUID()).size()==1,"regional reward not completed");
        });
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession")
    public static void raceRequiresSequentialCheckpoints(GameTestHelper helper){
        var level=helper.getLevel();var player=GameTestMockPlayers.create(helper);var pos=helper.absolutePos(new BlockPos(2,2,2));player.moveTo(pos.getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles","delivery_hud"));
        var d=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts().get("dynamiccontracts:local_circuit");
        java.util.Map<String,io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target> targets=new java.util.HashMap<>();
        for(int n=0;n<4;n++){String key=n==0?"source":"p"+n;targets.put(key,new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX()+n*24,pos.getY(),pos.getZ(),null,0,0));}
        long now=level.getServer().overworld().getGameTime();var i=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,targets,now,1);
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.accept(player,new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer(i,0,d.description(),d.deadlineTicks())),"accept");
        var storage=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer());
        player.moveTo(pos.offset(72,0,0).getCenter());io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        helper.assertTrue(storage.journal().active(player.getUUID()).orElseThrow().cursor()==0,"out-of-order checkpoint advanced");
        for(int n:new int[]{1,2,3,0}){player.moveTo(pos.offset(n*24,0,0).getCenter());io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);}
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);helper.assertTrue(storage.journal().completed(player.getUUID()).size()==1,"race not completed");helper.succeed();
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession")
    public static void suppliesConsumeScaledCargoAndFoundOnlyOnePost(GameTestHelper helper){
        var level=helper.getLevel();var player=GameTestMockPlayers.create(helper);var pos=helper.absolutePos(new BlockPos(2,2,2)).offset(128,0,128);level.getChunk(pos);player.moveTo(pos.getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles","delivery_hud"));
        var d=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts().get("dynamiccontracts:supply_post");
        var t=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),null,pos.getX(),pos.getZ());long now=level.getServer().overworld().getGameTime();
        var i=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,java.util.Map.of("source",t,"site",t),now,2);
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.accept(player,new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer(i,0,d.description(),d.deadlineTicks())),"accept");
        var storage=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer());io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);helper.assertTrue(storage.journal().active(player.getUUID()).orElseThrow().cursor()==1,"accepted missing cargo");
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG,64));io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        helper.assertTrue(storage.journal().active(player.getUUID()).orElseThrow().cursor()==2,"scaled 64 logs refused");
        io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        helper.assertTrue(storage.journal().completed(player.getUUID()).size()==1,"post contract did not complete");
        int y=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,pos.getX(),pos.getZ());
        helper.assertTrue(level.getBlockState(new BlockPos(pos.getX(),y-1,pos.getZ())).is(DispatcherBlocks.DISPATCH_BOARD.get()),"post board absent");
        helper.assertTrue(DeliveryContractStorage.of(level.getServer()).hasFoundedSettlement(t.dimension()+":"+t.regionX()+":"+t.regionZ()),"post dedup not recorded");
        helper.assertTrue(SettlementFounder.existingPostOrVillage(level,pos),"existing post is not recognized");helper.succeed();
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession",timeoutTicks=200)
    public static void bountyGroupDropsOneProofAndPaysOnce(GameTestHelper helper){
        var level=helper.getLevel();var player=GameTestMockPlayers.create(helper);var pos=helper.absolutePos(new BlockPos(2,2,2));player.moveTo(pos.getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles","delivery_hud"));
        var d=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts().get("dynamiccontracts:bounty");UUID issuer=UUID.randomUUID();
        var origin=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),issuer,0,0);
        var encounter=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(level.dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),null,0,0);long now=level.getServer().overworld().getGameTime();
        var i=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,java.util.Map.of("source",origin,"site",encounter),now,1);
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.accept(player,new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer(i,0,d.description(),d.deadlineTicks())),"accept");
        var storage=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer());io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        helper.succeedWhen(()->{
            var active=storage.journal().active(player.getUUID()).orElseThrow();
            if(active.cursor()==1){io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);active=storage.journal().active(player.getUUID()).orElseThrow();}
            helper.assertTrue(active.spawned().size()==3,"marked group not spawned");
            var reloaded=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.load(storage.save(new net.minecraft.nbt.CompoundTag(),level.registryAccess()),level.registryAccess());
            helper.assertTrue(reloaded.journal().active(player.getUUID()).orElseThrow().spawned().equals(active.spawned()),"spawn IDs not persisted");
            for(UUID id:active.spawned()){var entity=level.getEntity(id);if(entity instanceof net.minecraft.world.entity.LivingEntity living&&living.isAlive())living.hurt(level.damageSources().playerAttack(player),1000f);}
            helper.assertTrue(storage.journal().active(player.getUUID()).orElseThrow().allDefeated(),"actual combat deaths not counted");
            var drops=level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,new net.minecraft.world.phys.AABB(pos).inflate(24),e->e.getItem().is(net.minecraft.world.item.Items.NAME_TAG)&&e.getItem().getHoverName().getString().equals("Contract Proof"));
            helper.assertTrue(drops.size()==1,"expected one proof, got "+drops.size());
            var proof=drops.getFirst();proof.setNoPickUpDelay();proof.playerTouch(player);
            io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
            helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,issuer,pos),"proof return refused");
            io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);io.github.brooswitminecraft.couriercraft.contracts.ContractService.rewards(player,storage);
            helper.assertTrue(storage.journal().completed(player.getUUID()).size()==1,"bounty not complete");
        });
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession")
    public static void dataDefinedArchivistKeepsVanillaTradeSeparate(GameTestHelper helper){
        var level=helper.getLevel();var player=GameTestMockPlayers.create(helper);var librarian=helper.spawn(EntityType.VILLAGER,new BlockPos(2,2,2));
        librarian.setVillagerData(librarian.getVillagerData().setProfession(VillagerProfession.LIBRARIAN));
        player.moveTo(helper.absolutePos(new BlockPos(2,2,3)).getCenter());
        helper.setBlock(new BlockPos(1,2,2),net.minecraft.world.level.block.Blocks.LECTERN);var work=helper.absolutePos(new BlockPos(1,2,2));
        librarian.getBrain().setMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.JOB_SITE,net.minecraft.core.GlobalPos.of(level.dimension(),work));
        var role=io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.role(librarian,level).orElseThrow();
        helper.assertTrue(role.id().equals("dynamiccontracts:archivist")&&role.title().equals("Archivist"),"data-only role not resolved");
        var saved=new net.minecraft.nbt.CompoundTag();librarian.saveWithoutId(saved);
        var clone=EntityType.VILLAGER.create(level);if(clone==null){helper.fail("could not create reloaded villager");return;}clone.load(saved);
        helper.assertTrue(clone.getPersistentData().getString("DynamicContractsRole").equals(role.id()),"role identity not saved");
        var normal=new PlayerInteractEvent.EntityInteract(player,InteractionHand.MAIN_HAND,librarian);DispatcherInteractionHandler.onEntityInteract(normal);
        helper.assertFalse(normal.isCanceled(),"normal right click intercepted vanilla trade");
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("neoforge","advanced_open_screen"));
        player.setShiftKeyDown(true);var sneak=new PlayerInteractEvent.EntityInteract(player,InteractionHand.MAIN_HAND,librarian);DispatcherInteractionHandler.onEntityInteract(sneak);
        helper.assertTrue(sneak.isCanceled()&&player.containerMenu instanceof io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu,"sneak-right click not contracts");helper.succeed();
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession",batch="contractLeaderboardTwoPlayers")
    public static void contractLeaderboardTwoPlayers(GameTestHelper helper){
        var level=helper.getLevel();var a=GameTestMockPlayers.create(helper);var b=GameTestMockPlayers.create(helper);
        var pos=helper.absolutePos(new BlockPos(2,2,2));
        for(var p:java.util.List.of(a,b))ChannelAttributes.getOrCreateAdHocChannels(p.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles","delivery_hud"));
        var storage=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer());var journal=storage.journal();
        var low=finishScoredCourier(helper,a,pos,20);var middle=finishScoredCourier(helper,b,pos,120);var high=finishScoredCourier(helper,a,pos,300);
        helper.assertTrue(high.score()>middle.score()&&middle.score()>low.score(),"route-dependent scores not ordered");
        var board=journal.leaderboard("dynamiccontracts:local_courier",100).stream().filter(s->s.player().equals(a.getUUID())||s.player().equals(b.getUUID())).toList();
        helper.assertTrue(board.size()==2&&board.get(0).instance().equals(high.instance())&&board.get(1).instance().equals(middle.instance()),"best per player / stable ranking incorrect");
        helper.assertTrue(journal.scoreFor(low.instance()).isPresent(),"non-best completion must still earn score");
        helper.assertTrue(journal.leaderboard("dynamiccontracts:local_circuit",100).stream().noneMatch(s->s.player().equals(a.getUUID())||s.player().equals(b.getUUID())),"different type leaked scores");
        var old=storage.save(new net.minecraft.nbt.CompoundTag(),level.registryAccess());var reopened=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.load(old,level.registryAccess());
        helper.assertTrue(reopened.journal().leaderboard("dynamiccontracts:local_courier",100).equals(journal.leaderboard("dynamiccontracts:local_courier",100)),"board did not persist on save/reopen");
        var schema1=old.copy();schema1.putInt("Schema",1);schema1.remove("Scores");var migrated=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.load(schema1,level.registryAccess());
        helper.assertTrue(migrated.journal().scoreFor(high.instance()).orElseThrow().score()<=high.score(),"migration invented historical time bonus");
        helper.assertTrue(migrated.journal().scoreFor(high.instance()).isPresent(),"historical completion disappeared");
        var ui=io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.boards(journal,java.util.List.of("dynamiccontracts:local_courier","dynamiccontracts:regional_race"));
        helper.assertTrue(ui.size()==2&&ui.get(0).standings().stream().anyMatch(s->s.score()==high.score())&&ui.get(1).definition().equals("dynamiccontracts:regional_race"),"authoritative menu leaderboard snapshot missing eligible/locked board");
        helper.assertTrue(journal.rank(a.getUUID())==1,"two completions should not change rank");finishScoredCourier(helper,a,pos,70);helper.assertTrue(journal.rank(a.getUUID())==2,"third completion did not advance rank");
        helper.succeed();
    }
    private static io.github.brooswitminecraft.couriercraft.contracts.ContractJournal.ScoreEntry finishScoredCourier(GameTestHelper helper,ServerPlayer player,BlockPos pos,int distance){
        var level=helper.getLevel();player.moveTo(pos.getCenter());var d=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts().get("dynamiccontracts:local_courier");UUID issuer=UUID.randomUUID(),recipient=UUID.randomUUID();
        var dest=pos.offset(distance,0,0);String dimension=level.dimension().location().toString();
        var from=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(dimension,pos.getX(),pos.getY(),pos.getZ(),issuer,0,0);
        var to=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(dimension,dest.getX(),dest.getY(),dest.getZ(),recipient,0,0);long now=level.getServer().overworld().getGameTime();
        var i=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(UUID.randomUUID(),player.getUUID(),d,java.util.Map.of("source",from,"recipient",to),now,1);
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.accept(player,new io.github.brooswitminecraft.couriercraft.contracts.ContractOffers.Offer(i,distance,d.description(),d.deadlineTicks())),"accept scored courier");
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,issuer,pos),"scored pickup");player.moveTo(dest.getCenter());
        helper.assertTrue(io.github.brooswitminecraft.couriercraft.contracts.ContractService.interact(player,recipient,dest),"scored delivery");io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);io.github.brooswitminecraft.couriercraft.contracts.ContractService.tick(player,now);
        var j=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.of(level.getServer()).journal();helper.assertTrue(j.completed(player.getUUID()).stream().filter(c->c.id().equals(i.id())).count()==1,"duplicate completion");
        helper.assertFalse(j.accept(i),"completed instance accepted again");return j.scoreFor(i.id()).orElseThrow();
    }

    @GameTest(templateNamespace="dynamicvehicles",template="dispatch_profession",batch="longDefinitionLeaderboardWireRoundTrip")
    public static void longDefinitionLeaderboardWireRoundTrip(GameTestHelper helper){
        // Both IDs are valid distinct ResourceLocations and share a prefix longer than the old 240-char wire cap.
        String prefix="custom:"+"long_segment/".repeat(25);String first=ResourceLocation.parse(prefix+"first").toString(),second=ResourceLocation.parse(prefix+"second").toString();
        helper.assertTrue(first.length()>240&&second.length()>240&&!first.equals(second),"invalid long-ID witness");
        var original=io.github.brooswitminecraft.couriercraft.contracts.ContractData.current().contracts().get("dynamiccontracts:local_courier");
        var storage=new io.github.brooswitminecraft.couriercraft.contracts.ContractStorage();var journal=storage.journal();
        var a=java.util.UUID.randomUUID();var b=java.util.UUID.randomUUID();var pos=helper.absolutePos(new BlockPos(2,2,2));var target=new io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target(helper.getLevel().dimension().location().toString(),pos.getX(),pos.getY(),pos.getZ(),null,0,0);
        var ids=java.util.List.of(first,second);var people=java.util.List.of(a,b);var boards=new java.util.ArrayList<io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.Board>();
        for(int n=0;n<2;n++){
            String id=ids.get(n);var def=new io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition(id,"Identical title",original.description(),original.minRank(),original.maxRank(),original.baseReward(),original.rewardPerBlock(),original.deadlineTicks(),original.difficulty(),original.selectors(),original.steps(),original.scoring());
            var run=io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.materialize(java.util.UUID.randomUUID(),people.get(n),def,java.util.Map.of("source",target,"recipient",target),100,1);
            helper.assertTrue(journal.accept(run),"could not accept valid long-ID contract");while(!run.complete()){var next=run.advance();helper.assertTrue(journal.replace(run,next,200+n,"Player"+(n+1)),"could not complete long-ID contract");run=next;}
            var entries=journal.leaderboard(id,10).stream().map(e->new io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.Standing(e.playerName(),e.score(),e.elapsedTicks())).toList();
            boards.add(new io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.Board(id,def.title(),def.scoring().rule(),entries));
        }
        var restored=io.github.brooswitminecraft.couriercraft.contracts.ContractStorage.load(storage.save(new net.minecraft.nbt.CompoundTag(),helper.getLevel().registryAccess()),helper.getLevel().registryAccess());
        helper.assertTrue(restored.journal().leaderboard(first,10).getFirst().player().equals(a)&&restored.journal().leaderboard(second,10).getFirst().player().equals(b),"long persisted IDs collided or truncated");
        var wire=new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),helper.getLevel().registryAccess());
        try{
            io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.writeBoardViews(wire,boards);
            var views=io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.readBoardViews(wire);
            helper.assertTrue(views.equals(boards.stream().map(io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu.Board::view).toList())&&!wire.isReadable(),"long ID menu wire roundtrip changed board order or content");
            helper.assertTrue(views.get(0).standings().getFirst().player().equals("Player1")&&views.get(1).standings().getFirst().player().equals("Player2"),"same-title boards not distinct");
        }finally{wire.release();}helper.succeed();
    }

    /** MINECRAFT-323 AC4: a placed board's UUID survives its block entity being reloaded from NBT. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession")
    public static void dispatchBoardPersistsItsUuidAcrossReload(GameTestHelper helper) {
        BlockPos boardPos = new BlockPos(2, 2, 2);
        helper.setBlock(boardPos, DispatcherBlocks.DISPATCH_BOARD.get());
        BlockPos absoluteBoardPos = helper.absolutePos(boardPos);

        if (!(helper.getLevel().getBlockEntity(absoluteBoardPos) instanceof DispatchBoardBlockEntity boardEntity)) {
            helper.fail("expected a DispatchBoardBlockEntity at the placed board");
            return;
        }
        UUID firstId = boardEntity.getOrCreateBoardId();

        var registries = helper.getLevel().registryAccess();
        var saved = boardEntity.saveWithFullMetadata(registries);
        DispatchBoardBlockEntity reloaded = new DispatchBoardBlockEntity(absoluteBoardPos, boardEntity.getBlockState());
        reloaded.loadWithComponents(saved, registries);

        helper.assertTrue(reloaded.getOrCreateBoardId().equals(firstId),
                "the board's UUID must survive a save/reload instead of being regenerated");
        helper.succeed();
    }
}
