package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.contracts.ContractService;
import io.github.brooswitminecraft.couriercraft.contracts.Escorts;
import io.github.brooswitminecraft.couriercraft.contracts.Quest.Walk;
import io.github.brooswitminecraft.couriercraft.contracts.Quest.Ward;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Real villagers who walk on real ground beside a player. The server itself looks after them, as it does in a game;
 * the tests only move the player, click and wait. Each has its own strip of land, west of the ones in {@link QuestGameTests}.
 */
@GameTestHolder(io.github.brooswitminecraft.couriercraft.CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class EscortGameTests {
    private EscortGameTests() {}

    private static Villager villager(GameTestHelper helper, int z, int east) {
        ServerLevel level = helper.getLevel();
        int x = QuestGameTests.HOME_X + east;
        level.setChunkForced(x >> 4, z >> 4, true);
        level.getChunk(x >> 4, z >> 4);
        Villager villager = EntityType.VILLAGER.spawn(level, new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z), MobSpawnType.COMMAND);
        helper.assertTrue(villager != null, "no villager");
        villager.setPersistenceRequired();
        return villager;
    }
    private static int east(Villager villager) {
        return villager.getBlockX() - QuestGameTests.HOME_X;
    }
    private static Ward ward(QuestGameTests.Quest quest) {
        return quest.active().quest().wards().getFirst();
    }
    /** Puts the player four blocks ahead of the villager on the way to a place, or on the place itself. Checks that nobody is carried there by magic. */
    private static void lead(GameTestHelper helper, QuestGameTests.Quest quest, Villager villager, int to, AtomicReference<Vec3> last) {
        Vec3 now = villager.position(), before = last.getAndSet(now);
        helper.assertTrue(before == null || before.distanceTo(now) < 8, "the villager jumped from " + before + " to " + now);
        int from = east(villager);
        quest.go(Math.abs(to - from) <= 4 ? to : from + 4 * Integer.signum(to - from));
    }
    private static void save(GameTestHelper helper, QuestGameTests.Quest quest) {
        var reopened = QuestSaveGameTests.reopen(helper.getLevel(), quest.storage());
        helper.assertTrue(reopened.journal().active(quest.player().getUUID()).orElseThrow().equals(quest.active()), "the escort changed over a save");
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aVillagerIsWalkedToTheInnAndPaidOnce", timeoutTicks = 4000)
    public static void aVillagerIsWalkedToTheInnAndPaidOnce(GameTestHelper helper) {
        int z = -6000;
        Villager traveller = villager(helper, z, 10);
        var quest = QuestGameTests.start(helper, "homeward", z, Map.of("traveller", 10, "inn", 50), Map.of("traveller", traveller.getUUID()));
        var other = QuestGameTests.start(helper, "homeward", z, Map.of("traveller", 10, "inn", 50), Map.of("traveller", traveller.getUUID()));
        AtomicReference<Vec3> last = new AtomicReference<>(), waiting = new AtomicReference<>();
        helper.assertTrue(quest.active().marker(0).x() == QuestGameTests.HOME_X + 10, "the mark doesn't lead to the villager");
        quest.go(10);
        helper.assertTrue(quest.click(traveller.getUUID()) && ward(quest).walk() == Walk.FOLLOWS, "the villager doesn't come along");
        helper.assertTrue(quest.active().marker(0).x() == QuestGameTests.HOME_X + 50, "the mark doesn't lead to the inn");
        other.go(10);
        helper.assertTrue(other.click(traveller.getUUID()) && ward(other).walk() == Walk.OWN, "two players lead the same villager");
        quest.go(50);
        helper.assertTrue(quest.open().equals(List.of("lead")), "arrived without the villager: " + quest.open());
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(ward(quest).walk() == Walk.BEHIND, "left behind and nobody noticed"))
                .thenIdle(40).thenExecute(() -> waiting.set(traveller.position())).thenIdle(60).thenExecute(() -> {
            helper.assertTrue(traveller.position().distanceTo(waiting.get()) < 3, "a villager who can't keep up doesn't wait");
            helper.assertTrue(Math.abs(quest.active().marker(0).x() - traveller.getBlockX()) <= 3, "the mark doesn't lead back to the villager");
            quest.go(east(traveller) + 3);
        }).thenWaitUntil(() -> helper.assertTrue(ward(quest).walk() == Walk.FOLLOWS, "the player came back, but the villager doesn't follow")).thenWaitUntil(() -> {
            lead(helper, quest, traveller, 50, last);
            helper.assertTrue(east(traveller) >= 26, "not half way yet: " + east(traveller));
        }).thenExecute(() -> {
            helper.assertTrue(quest.click(traveller.getUUID()) && ward(quest).walk() == Walk.WAITS, "the villager doesn't wait when asked");
            save(helper, quest);
        }).thenIdle(20).thenExecute(() -> waiting.set(traveller.position())).thenIdle(100).thenExecute(() -> {
            helper.assertTrue(traveller.position().distanceTo(waiting.get()) < 3, "the villager was asked to wait, but went on");
            helper.assertTrue(quest.click(traveller.getUUID()) && ward(quest).walk() == Walk.FOLLOWS, "the villager doesn't go on");
            last.set(null);
        }).thenWaitUntil(() -> {
            lead(helper, quest, traveller, 50, last);
            helper.assertTrue(quest.open().equals(List.of("back")), "not at the inn yet: " + east(traveller));
        }).thenExecute(() -> {
            helper.assertTrue(Math.abs(east(traveller) - 50) <= 8, "arrived somewhere else: " + east(traveller));
            helper.assertTrue(ward(quest).walk() == Walk.OWN && !quest.click(traveller.getUUID()), "the villager isn't free after the arrival");
            traveller.kill();
        }).thenIdle(2).thenExecute(() -> {
            helper.assertTrue(quest.running() && !other.running(), "the wrong contract ended with the villager");
            quest.go(0);
            QuestGameTests.paidOnce(helper, quest, 150);
        }).thenSucceed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aVillagerFromElsewhereIsMetAndBroughtHome", timeoutTicks = 4000)
    public static void aVillagerFromElsewhereIsMetAndBroughtHome(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -6400;
        Villager pilgrim = villager(helper, z, 60), neighbor = villager(helper, z, 70);
        neighbor.setNoAi(true);
        var quest = QuestGameTests.start(helper, "pilgrim", z, Map.of("pilgrim", 60, "bridge", 36, "ford", 90), Map.of());
        // Taken work makes it a village.
        int x = QuestGameTests.HOME_X + 64;
        BlockPos work = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z + 4), z + 4);
        level.setBlockAndUpdate(work, Blocks.LECTERN.defaultBlockState());
        var poi = level.getPoiManager();
        if (poi.getType(work).isEmpty()) poi.add(work, level.registryAccess().registryOrThrow(Registries.POINT_OF_INTEREST_TYPE).getHolderOrThrow(PoiTypes.LIBRARIAN));
        poi.take(type -> type.is(PoiTypes.LIBRARIAN), (type, pos) -> pos.equals(work), work, 2);
        AtomicReference<Vec3> last = new AtomicReference<>();
        helper.assertTrue(ward(quest).person() == null && quest.open().equals(List.of("bridge", "ford")), "somebody was chosen before the player came");
        helper.startSequence().thenWaitUntil(() -> {
            quest.go(60);
            helper.assertTrue(ward(quest).person() != null, "nobody was met yet");
        }).thenExecute(() -> {
            Villager met = (Villager) level.getEntity(ward(quest).person());
            Villager left = met == pilgrim ? neighbor : pilgrim;
            helper.assertTrue(met != null && met != left, "met nobody who is there");
            left.kill();
        }).thenIdle(2).thenExecute(() -> {
            Villager met = (Villager) level.getEntity(ward(quest).person());
            helper.assertTrue(quest.running(), "the death of somebody else ended the contract");
            quest.tick(quest.now());
            helper.assertTrue(met.getUUID().equals(ward(quest).person()), "somebody else took the place");
            met.setNoAi(false);
            quest.go(east(met));
            helper.assertTrue(quest.click(met.getUUID()), "the villager doesn't come along");
            save(helper, quest);
        }).thenWaitUntil(() -> {
            lead(helper, quest, (Villager) level.getEntity(ward(quest).person()), 36, last);
            helper.assertTrue(quest.open().equals(List.of("home")), "not over the bridge yet: " + quest.open());
        }).thenExecute(() -> helper.assertTrue(ward(quest).walk() == Walk.FOLLOWS, "the walk ended at the bridge")).thenWaitUntil(() -> {
            lead(helper, quest, (Villager) level.getEntity(ward(quest).person()), 0, last);
            helper.assertFalse(quest.running() && quest.open().equals(List.of("home")), "not home yet");
        }).thenExecute(() -> QuestGameTests.paidOnce(helper, quest, 200)).thenSucceed();
    }

    /** By a blow, by a zombie, by lightning, while the player is away, and somebody who was never led at all. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "everyDeathOfTheVillagerFailsTheContract", timeoutTicks = 600)
    public static void everyDeathOfTheVillagerFailsTheContract(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -6800;
        Villager struck = villager(helper, z, 10), bitten = villager(helper, z, 20), burnt = villager(helper, z, 30), alone = villager(helper, z, 40), healer = villager(helper, z, 50);
        var byBlow = homeward(helper, z, struck, 10);
        var byZombie = homeward(helper, z, bitten, 20);
        var byLightning = homeward(helper, z, burnt, 30);
        var away = homeward(helper, z, alone, 40);
        var kept = QuestGameTests.start(helper, "herbs", z, Map.of("healer", 50, "woods", 80), Map.of("healer", healer.getUUID()));

        struck.hurt(level.damageSources().generic(), 1000f);
        Zombie zombie = EntityType.ZOMBIE.create(level);
        zombie.moveTo(bitten.position());
        bitten.hurt(level.damageSources().mobAttack(zombie), 1000f);
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        bolt.moveTo(burnt.position());
        burnt.thunderHit(level, bolt);
        helper.assertTrue(burnt.isRemoved(), "lightning didn't turn the villager into a witch");
        helper.assertTrue(kept.running() && !kept.click(healer.getUUID()), "somebody who only has to live is led away");
        kept.go(80); kept.go(0);
        helper.assertTrue(kept.open().equals(List.of("pay")), "reward not open before death fixture");
        healer.kill();
        kept.tick(kept.now()); // same tick, before the post-event death confirmation
        helper.assertTrue(kept.running() && kept.count(Items.EMERALD) == 0
                && kept.storage().journal().scoreFor(kept.plan().id()).isEmpty(),
                "a pending ward death must not pay or record a score");

        var journal = away.storage().journal();
        UUID player = away.player().getUUID();
        level.getServer().getPlayerList().remove(away.player());
        alone.kill();
        helper.startSequence().thenIdle(2).thenExecute(() -> {
            failed(helper, byBlow, "a blow");
            failed(helper, byZombie, "a zombie");
            failed(helper, byLightning, "lightning");
            failed(helper, kept, "the death of the healer");
            failed(helper, away, "a death while the player was away");
            helper.assertTrue(journal.allNews().get(player).size() == 1 && journal.allNews().get(player).getFirst().startsWith("Contract failed: Homeward"), "no news for the player who was away");
            helper.assertTrue(QuestSaveGameTests.reopen(level, away.storage()).journal().allNews().equals(journal.allNews()), "the news changed over a save");
            ContractService.login(away.player());
            helper.assertFalse(journal.allNews().containsKey(player), "the news would be told twice");
        }).thenSucceed();
    }

    /** What another mod does about a death, by villager. It has its say after everybody else. */
    private static final Map<UUID, Consumer<LivingDeathEvent>> RESCUERS = new ConcurrentHashMap<>();
    private static final Set<UUID> UNCHANGED = ConcurrentHashMap.newKeySet();
    private static boolean listening;
    private static void listen() {
        if (listening) return;
        listening = true;
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (LivingDeathEvent event) -> {
            var rescuer = RESCUERS.get(event.getEntity().getUUID());
            if (rescuer != null) rescuer.accept(event);
        });
        NeoForge.EVENT_BUS.addListener((LivingConversionEvent.Pre event) -> {
            if (UNCHANGED.contains(event.getEntity().getUUID())) event.setCanceled(true);
        });
    }
    /** Called off at once, called off with the health back later, called off but dead all the same, not turned into a witch, and only said to be. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "onlyARealLossFailsTheContract", timeoutTicks = 600)
    public static void onlyARealLossFailsTheContract(GameTestHelper helper) {
        listen();
        ServerLevel level = helper.getLevel();
        int z = -8400;
        Villager saved = villager(helper, z, 10), late = villager(helper, z, 20), lost = villager(helper, z, 30), spared = villager(helper, z, 40), same = villager(helper, z, 50);
        List<Villager> living = List.of(saved, late, spared, same);
        var quests = List.of(homeward(helper, z, saved, 10), homeward(helper, z, late, 20), homeward(helper, z, spared, 40), homeward(helper, z, same, 50));
        var dead = homeward(helper, z, lost, 30);
        RESCUERS.put(saved.getUUID(), event -> { event.setCanceled(true); saved.setHealth(saved.getMaxHealth()); });
        RESCUERS.put(late.getUUID(), event -> event.setCanceled(true));
        RESCUERS.put(lost.getUUID(), event -> event.setCanceled(true));
        UNCHANGED.add(spared.getUUID());

        for (Villager villager : List.of(saved, late, lost)) villager.hurt(level.damageSources().generic(), 1000f);
        helper.assertTrue(saved.isAlive() && late.isDeadOrDying() && lost.isDeadOrDying(), "the deaths weren't called off as planned");
        spared.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 1200));
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        bolt.moveTo(spared.position());
        spared.thunderHit(level, bolt);
        helper.assertTrue(spared.isAlive() && spared.getHealth() < spared.getMaxHealth(), "the lightning did more or less than planned");
        EventHooks.onLivingConvert(same, EntityType.WITCH.create(level));
        helper.startSequence().thenIdle(8).thenExecute(() -> {
            helper.assertTrue(dead.running(), "a death that was called off counts before the villager is gone");
            late.setHealth(late.getMaxHealth());
        }).thenIdle(40).thenExecute(() -> {
            for (int n = 0; n < quests.size(); n++) helper.assertTrue(quests.get(n).running() && ward(quests.get(n)).loss() == null && living.get(n).isAlive(), "a contract ended without a loss: " + n);
            helper.assertTrue(lost.isRemoved(), "the villager without health is still there");
            failed(helper, dead, "a death that was called off and came all the same");
            // The same villagers can still die for good.
            RESCUERS.clear();
            UNCHANGED.clear();
            living.forEach(Villager::kill);
        }).thenIdle(2).thenExecute(() -> quests.forEach(quest -> failed(helper, quest, "the real death"))).thenSucceed();
    }

    /** On a roof, under it, one on each, and at the end on one floor. The place is the ground there, or where somebody waits. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bothArriveOnTheRightFloor", timeoutTicks = 200)
    public static void bothArriveOnTheRightFloor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -8800;
        Villager first = villager(helper, z, 10), second = villager(helper, z, 20);
        first.setNoAi(true);
        second.setNoAi(true);
        int x = QuestGameTests.HOME_X, ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + 50, z);
        var toPlace = QuestGameTests.start(helper, "homeward", z, Map.of("traveller", 10, "inn", 50), Map.of("traveller", first.getUUID()));
        var toKeeper = QuestGameTests.start(helper, "homeward", z, Map.of("traveller", 20, "inn", 70), Map.of("traveller", second.getUUID(), "inn", UUID.randomUUID()));
        toPlace.go(10);
        toKeeper.go(20);
        helper.assertTrue(toPlace.click(first.getUUID()) && toKeeper.click(second.getUUID()), "the villagers don't come along");
        // Beside the place, so the ground of the place itself stays under the sky. A tree on it is no ground either.
        int roof = ground + 13, step = ground + 5;
        for (int dx = 1; dx <= 4; dx++) for (int dz = -1; dz <= 1; dz++) {
            level.setBlockAndUpdate(new BlockPos(x + 50 + dx, roof - 1, z + dz), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(new BlockPos(x + 50 - dx, step - 1, z + dz), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(new BlockPos(x + 68 + dx, roof - 1, z + dz), Blocks.STONE.defaultBlockState());
        }
        for (int y = ground; y < ground + 12; y++) level.setBlockAndUpdate(new BlockPos(x + 50, y, z), Blocks.OAK_LOG.defaultBlockState());
        apart(helper, toPlace, first, 52, roof, 52, ground, "the player on the roof, the villager under it");
        apart(helper, toPlace, first, 52, ground, 52, roof, "the villager on the roof, the player under it");
        apart(helper, toPlace, first, 52, roof, 53, roof, "both on the roof");
        apart(helper, toPlace, first, 48, step, 48, ground, "both near enough to the ground, but on two floors");
        apart(helper, toPlace, first, 45, ground, 55, ground, "both there, but on two sides");
        apart(helper, toKeeper, second, 70, roof, 71, roof, "both on the roof over the innkeeper");
        apart(helper, toKeeper, second, 70, roof, 70, ground, "the player on the innkeeper's roof");
        stand(toPlace, first, 48, ground, 47, ground);
        helper.assertTrue(toPlace.open().equals(List.of("back")), "together on the ground, and not arrived");
        // The roof is over the innkeeper's head, so the top of the world isn't where they are.
        stand(toKeeper, second, 70, ground, 71, ground);
        helper.assertTrue(toKeeper.open().equals(List.of("back")), "together with the innkeeper, and not arrived");
        helper.succeed();
    }
    private static void stand(QuestGameTests.Quest quest, Villager villager, int player, int playerY, int east, int y) {
        int z = quest.z();
        villager.moveTo(QuestGameTests.HOME_X + east + .5, y, z + .5);
        quest.player().moveTo(QuestGameTests.HOME_X + player + .5, playerY, z + .5);
        quest.tick(quest.now());
    }
    private static void apart(GameTestHelper helper, QuestGameTests.Quest quest, Villager villager, int player, int playerY, int east, int y, String how) {
        stand(quest, villager, player, playerY, east, y);
        helper.assertTrue(quest.open().equals(List.of("lead")), "arrived with " + how);
    }
    private static QuestGameTests.Quest homeward(GameTestHelper helper, int z, Villager traveller, int east) {
        var quest = QuestGameTests.start(helper, "homeward", z, Map.of("traveller", east, "inn", 90), Map.of("traveller", traveller.getUUID()));
        quest.go(east);
        helper.assertTrue(quest.click(traveller.getUUID()), "the villager doesn't come along");
        return quest;
    }
    private static void failed(GameTestHelper helper, QuestGameTests.Quest quest, String after) {
        var journal = quest.storage().journal();
        helper.assertFalse(quest.running(), "the contract goes on after " + after);
        helper.assertTrue(quest.count(Items.EMERALD) == 0 && journal.scoreFor(quest.plan().id()).isEmpty() && journal.completed(quest.player().getUUID()).isEmpty(), "paid or scored after " + after);
    }

    /** The land goes to sleep with the villager on it for longer than a missing one is waited for, and wakes up again. Later the villager is gone from land that is awake. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "sleepingLandIsNoDeathAndAMissingVillagerIsNoFault", timeoutTicks = 8000)
    public static void sleepingLandIsNoDeathAndAMissingVillagerIsNoFault(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -7200;
        Villager traveller = villager(helper, z, 10);
        UUID person = traveller.getUUID();
        var quest = homeward(helper, z, traveller, 10);
        BlockPos place = traveller.blockPosition();
        long[] missing = {0};
        helper.startSequence().thenExecute(() -> force(level, z, false)).thenWaitUntil(() ->
                helper.assertTrue(level.getEntity(person) == null && !level.hasChunk(place.getX() >> 4, place.getZ() >> 4), "the land is still awake"))
                .thenIdle(Escorts.MISSED + 100).thenExecute(() -> {
            helper.assertTrue(quest.running() && ward(quest).missingSince() == 0 && ward(quest).loss() == null, "a villager on sleeping land was given up");
            helper.assertFalse(level.hasChunk(place.getX() >> 4, place.getZ() >> 4), "the escort woke the land");
            save(helper, quest);
            force(level, z, true);
        }).thenWaitUntil(() -> helper.assertTrue(level.getEntity(person) instanceof Villager back && back.isAlive() && back != traveller, "the villager isn't back yet")).thenIdle(40).thenExecute(() -> {
            helper.assertTrue(quest.running() && person.equals(ward(quest).person()) && ward(quest).walk() == Walk.FOLLOWS, "the walk doesn't go on");
            level.getServer().getPlayerList().remove(quest.player());
            level.getEntity(person).discard();
            missing[0] = level.getServer().overworld().getGameTime();
        }).thenIdle(Escorts.MISSED - 100).thenExecute(() -> helper.assertTrue(quest.running() && ward(quest).missingSince() != 0, "given up too early, or not missed"))
                .thenWaitUntil(() -> helper.assertFalse(quest.running(), "a villager who is gone is waited for without end")).thenExecute(() -> {
            helper.assertTrue(level.getServer().overworld().getGameTime() - missing[0] >= Escorts.MISSED, "given up too early");
            failed(helper, quest, "the villager was gone");
            helper.assertTrue(quest.storage().journal().allNews().get(quest.player().getUUID()).getFirst().startsWith("Contract over: Homeward"), "called a failure");
        }).thenSucceed();
    }
    private static void force(ServerLevel level, int z, boolean on) {
        for (int x = QuestGameTests.HOME_X - 32; x <= QuestGameTests.HOME_X + 128; x += 16) for (int dz = -48; dz <= 48; dz += 16) level.setChunkForced(x >> 4, (z + dz) >> 4, on);
    }
}
