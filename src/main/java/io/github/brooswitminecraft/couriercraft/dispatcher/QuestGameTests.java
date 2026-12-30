package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.contracts.ContractData;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.ContractOffers;
import io.github.brooswitminecraft.couriercraft.contracts.ContractService;
import io.github.brooswitminecraft.couriercraft.contracts.ContractStorage;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Quests of named objectives, played through the same calls as a player's clicks and the server's ticks.
 *
 * <p>The quests are test data (namespace {@code questtest}, never in the released jar) and share no code of their
 * own: a new shape of quest is a new file. Each has its own strip of land, as the bounties do.
 */
@GameTestHolder(io.github.brooswitminecraft.couriercraft.CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class QuestGameTests {
    static final int HOME_X = -400;

    private QuestGameTests() {}

    record Quest(ServerPlayer player, UUID issuer, ContractInstance plan, ContractStorage storage, long now, int z) {
        ContractInstance active() {
            return storage.journal().active(player.getUUID()).orElseThrow();
        }
        boolean running() {
            return storage.journal().active(player.getUUID()).isPresent();
        }
        List<String> open() {
            var active = active();
            return active.open().stream().map(n -> active.quest().nodes().get(n).name()).toList();
        }
        /** Goes there and lets the server look once. */
        void go(int east) {
            int x = HOME_X + east;
            player.moveTo(x + .5, player.serverLevel().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z + .5);
            tick(now);
        }
        void tick(long at) {
            ContractService.tick(player, at);
        }
        boolean click(UUID villager) {
            return ContractService.interact(player, villager, player.blockPosition());
        }
        int count(Item item) {
            return player.getInventory().items.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
        }
    }

    /** Accepts a quest whose places lie at these distances east of home, where the player stands. */
    private static Quest start(GameTestHelper helper, String name, int z, Map<String, Integer> places, UUID friend) {
        return start(helper, name, z, places, Map.of("friend", friend));
    }
    /** @param people who is already known at which place when the contract is offered */
    static Quest start(GameTestHelper helper, String name, int z, Map<String, Integer> places, Map<String, UUID> people) {
        ServerLevel level = helper.getLevel();
        for (int x = HOME_X - 32; x <= HOME_X + 128; x += 16) for (int dz = -48; dz <= 48; dz += 16) {
            level.setChunkForced(x >> 4, (z + dz) >> 4, true);
            level.getChunk(x >> 4, (z + dz) >> 4);
        }
        ServerPlayer player = GameTestMockPlayers.create(helper);
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles", "delivery_hud"));
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, HOME_X, z);
        player.moveTo(HOME_X + .5, y, z + .5);
        String dimension = level.dimension().location().toString();
        UUID issuer = UUID.randomUUID();
        Map<String, ContractInstance.Target> targets = new HashMap<>();
        targets.put("issuer", new ContractInstance.Target(dimension, HOME_X, y, z, issuer, 0, 0));
        places.forEach((place, east) -> targets.put(place, new ContractInstance.Target(dimension, HOME_X + east, y, z, people.get(place), 0, 0)));
        var definition = ContractData.current().contracts().get("questtest:" + name);
        helper.assertTrue(definition != null, "the test quest " + name + " didn't load");
        long now = level.getServer().overworld().getGameTime();
        var plan = ContractInstance.materialize(UUID.randomUUID(), player.getUUID(), definition, targets, now, 1, targets.get("issuer"));
        helper.assertTrue(ContractService.accept(player, new ContractOffers.Offer(plan, plan.plannedDistance(), definition.description(), definition.deadlineTicks())), "accept");
        return new Quest(player, issuer, plan, ContractStorage.of(level.getServer()), now, z);
    }

    static void paidOnce(GameTestHelper helper, Quest quest, int score) {
        quest.tick(quest.now());
        helper.assertFalse(quest.running(), "the quest didn't finish: " + (quest.running() ? quest.open() : ""));
        quest.tick(quest.now());
        ContractService.rewards(quest.player(), quest.storage());
        helper.assertTrue(quest.count(Items.EMERALD) == quest.plan().reward(), "paid " + quest.count(Items.EMERALD) + " of " + quest.plan().reward());
        int got = quest.storage().journal().scoreFor(quest.plan().id()).orElseThrow().score();
        helper.assertTrue(got == score, "score " + got + " instead of " + score);
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aChoiceOfWayIsPaidOnceForTheWayTaken", timeoutTicks = 200)
    public static void aChoiceOfWayIsPaidOnceForTheWayTaken(GameTestHelper helper) {
        UUID friend = UUID.randomUUID();
        Quest quest = start(helper, "crossroads", -2400, Map.of("hill", 50, "river", 90, "friend", 10), friend);
        helper.assertTrue(quest.plan().plannedDistance() == 90, "the promise isn't the shorter way: " + quest.plan().plannedDistance());
        helper.assertFalse(quest.click(friend), "delivered before anything was collected");
        helper.assertTrue(quest.click(quest.issuer()) && quest.count(Items.PAPER) == 1, "no parcel");
        helper.assertTrue(quest.open().equals(List.of("hill", "river")), "not both ways are open: " + quest.open());
        quest.go(90);
        helper.assertTrue(quest.open().equals(List.of("deliver")), "the way wasn't chosen: " + quest.open());
        quest.go(50);
        helper.assertTrue(quest.open().equals(List.of("deliver")), "the other way counted too: " + quest.open());
        quest.go(10);
        helper.assertTrue(quest.click(friend) && quest.count(Items.PAPER) == 0, "the parcel wasn't taken");
        helper.assertFalse(quest.click(friend), "delivered twice");
        paidOnce(helper, quest, 100 + 90 + 20);
        helper.succeed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "objectivesInAnyOrderSurviveASave", timeoutTicks = 200)
    public static void objectivesInAnyOrderSurviveASave(GameTestHelper helper) {
        Quest quest = start(helper, "survey", -2800, Map.of("north", 40, "east", 70, "south", 100), Map.of());
        quest.go(100);
        quest.go(40);
        helper.assertTrue(quest.open().equals(List.of("east", "bread")), "wrong places left: " + quest.open());
        quest.go(0);
        helper.assertTrue(quest.click(quest.issuer()) && quest.open().contains("bread"), "bread was taken from an empty bag");
        quest.player().getInventory().setItem(0, new ItemStack(Items.BREAD, 5));
        helper.assertTrue(quest.click(quest.issuer()) && quest.count(Items.BREAD) == 2, "expected 3 bread to be taken, 2 left: " + quest.count(Items.BREAD));
        helper.assertFalse(quest.click(quest.issuer()), "bread was asked for twice");

        helper.assertTrue(QuestSaveGameTests.reopen(helper.getLevel(), quest.storage()).journal().active(quest.player().getUUID()).orElseThrow().equals(quest.active()), "the quest changed over a save");

        quest.go(70);
        helper.assertTrue(quest.open().equals(List.of("report")), "not everything was seen: " + quest.open());
        quest.go(0);
        paidOnce(helper, quest, 100 + 3 * 20 + 3 * 5);
        helper.succeed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aMissedTimeOpensTheOtherWayAndThenFails", timeoutTicks = 200)
    public static void aMissedTimeOpensTheOtherWayAndThenFails(GameTestHelper helper) {
        Quest quest = start(helper, "second_chance", -3200, Map.of("gate", 40, "tunnel", 80), Map.of());
        quest.tick(quest.now() + 1200);
        helper.assertTrue(quest.open().equals(List.of("gate")), "the gate closed early: " + quest.open());
        quest.tick(quest.now() + 1201);
        helper.assertTrue(quest.open().equals(List.of("tunnel")), "no second chance: " + quest.open());
        quest.go(40);
        helper.assertTrue(quest.open().equals(List.of("tunnel")), "the closed gate still counted: " + quest.open());
        quest.go(0);
        quest.tick(quest.now() + 2401);
        helper.assertTrue(quest.running(), "the second time ran out early");
        quest.tick(quest.now() + 2402);
        helper.assertFalse(quest.running() || ContractService.hasActive(quest.player()), "the failed contract goes on");
        quest.tick(quest.now() + 2403);
        var journal = quest.storage().journal();
        helper.assertTrue(quest.count(Items.EMERALD) == 0 && journal.completed(quest.player().getUUID()).isEmpty() && journal.scoreFor(quest.plan().id()).isEmpty(),
                "a failed contract was paid or scored");
        var again = ContractData.current().contracts().get("questtest:second_chance");
        helper.assertTrue(ContractService.accept(quest.player(), new ContractOffers.Offer(quest.plan(), 0, again.description(), again.deadlineTicks())), "no new contract after a failed one");
        quest.go(40);
        quest.tick(quest.now());
        helper.assertTrue(!quest.running() && quest.count(Items.EMERALD) == quest.plan().reward(), "in time but not paid");
        helper.succeed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "fightingAndPayingBothEndAToll", timeoutTicks = 400)
    public static void fightingAndPayingBothEndAToll(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Quest payer = start(helper, "toll", -3600, Map.of("road", 40), Map.of());
        payer.player().getInventory().setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        helper.assertTrue(payer.click(payer.issuer()) && payer.count(Items.IRON_INGOT) == 0, "the toll wasn't taken");
        payer.tick(payer.now());
        paidOnce(helper, payer, 104);

        Quest fighter = start(helper, "toll", -4000, Map.of("road", 40), Map.of());
        fighter.go(40);
        helper.startSequence().thenWaitUntil(() -> {
            if (fighter.active().spawned().isEmpty()) fighter.tick(fighter.now());
            helper.assertTrue(fighter.active().spawned().size() == 2 && fighter.active().spawned().stream().allMatch(id -> level.getEntity(id) instanceof LivingEntity), "nobody at the road yet");
        }).thenExecute(() -> {
            helper.assertTrue(fighter.open().equals(List.of("win")), "the toll can still be paid: " + fighter.open());
            for (UUID id : fighter.active().spawned()) ((LivingEntity) level.getEntity(id)).hurt(level.damageSources().playerAttack(fighter.player()), 1000f);
            fighter.tick(fighter.now());
            fighter.go(0);
            paidOnce(helper, fighter, 160);
        }).thenSucceed();
    }

    private static List<UUID> group(Quest quest, String camp) {
        var active = quest.active();
        return active.members(active.quest().nodes().stream().map(node -> node.name()).toList().indexOf(camp));
    }
    /** Goes there and waits until the whole group stands in the world. */
    private static void meet(GameTestHelper helper, Quest quest, String camp, int east, int size) {
        if (group(quest, camp).isEmpty()) quest.go(east);
        helper.assertTrue(group(quest, camp).size() == size && group(quest, camp).stream().allMatch(id -> helper.getLevel().getEntity(id) instanceof Mob), "nobody at " + camp + " yet");
        for (UUID id : group(quest, camp)) ((Mob) helper.getLevel().getEntity(id)).setNoAi(true);
    }
    /** Defeats the group and picks up its one proof. */
    private static void defeat(GameTestHelper helper, Quest quest, String camp) {
        ServerLevel level = helper.getLevel();
        for (UUID id : group(quest, camp)) ((LivingEntity) level.getEntity(id)).hurt(level.damageSources().playerAttack(quest.player()), 1000f);
        int had = quest.count(Items.NAME_TAG);
        var proofs = level.getEntitiesOfClass(ItemEntity.class, new AABB(quest.player().blockPosition()).inflate(24), item -> item.getItem().is(Items.NAME_TAG));
        helper.assertTrue(proofs.size() == 1, camp + " dropped " + proofs.size() + " proofs");
        proofs.getFirst().setNoPickUpDelay();
        proofs.getFirst().playerTouch(quest.player());
        helper.assertTrue(quest.count(Items.NAME_TAG) == had + 1, "the proof wasn't picked up");
        quest.tick(quest.now());
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "twoGroupsAreMetAndProvedInAnyOrder", timeoutTicks = 400)
    public static void twoGroupsAreMetAndProvedInAnyOrder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Quest quest = start(helper, "two_camps", -4400, Map.of("hill", 40, "woods", 90), Map.of());
        helper.startSequence().thenWaitUntil(() -> meet(helper, quest, "woods_camp", 90, 1)).thenExecute(() -> {
            helper.assertTrue(quest.open().equals(List.of("hill_camp", "clear_woods")), "wrong objectives with one camp found: " + quest.open());
            defeat(helper, quest, "woods_camp");
            helper.assertTrue(quest.open().equals(List.of("hill_camp", "woods_proof")), "the woods aren't cleared: " + quest.open());
            quest.go(0);
            helper.assertTrue(quest.click(quest.issuer()) && quest.count(Items.NAME_TAG) == 0 && quest.open().equals(List.of("hill_camp")), "the first proof wasn't taken: " + quest.open());
        }).thenWaitUntil(() -> meet(helper, quest, "hill_camp", 40, 2)).thenExecute(() -> {
            helper.assertTrue(quest.active().defeated().size() == 1 && quest.open().equals(List.of("clear_hill")), "the second camp counts as cleared: " + quest.open());
            var reopened = QuestSaveGameTests.reopen(level, quest.storage());
            helper.assertTrue(reopened.journal().active(quest.player().getUUID()).orElseThrow().equals(quest.active()), "the groups changed over a save");
            defeat(helper, quest, "hill_camp");
            quest.go(0);
            helper.assertTrue(quest.click(quest.issuer()), "the second proof wasn't taken");
            paidOnce(helper, quest, 100 + 3 * 30);
        }).thenSucceed();
    }

    /** One contract ends paid, one failed, one expired. Each time somebody it brought is still about. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "whatAContractBroughtGoesWhenItEnds", timeoutTicks = 600)
    public static void whatAContractBroughtGoesWhenItEnds(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Quest paid = start(helper, "two_camps", -4800, Map.of("hill", 40, "woods", 90), Map.of());
        Quest failed = start(helper, "two_camps", -5200, Map.of("hill", 40, "woods", 90), Map.of());
        Quest expired = start(helper, "two_camps", -5600, Map.of("hill", 40, "woods", 90), Map.of());
        ServerPlayer other = GameTestMockPlayers.create(helper);
        Mob[] spared = {null};
        helper.startSequence().thenWaitUntil(() -> meet(helper, paid, "woods_camp", 90, 1)).thenWaitUntil(() -> meet(helper, paid, "hill_camp", 40, 2))
                .thenWaitUntil(() -> meet(helper, failed, "hill_camp", 40, 2)).thenWaitUntil(() -> meet(helper, expired, "woods_camp", 90, 1)).thenExecute(() -> {
            Mob woods = (Mob) level.getEntity(group(paid, "woods_camp").getFirst());
            helper.assertFalse(keptOut(woods), "a monster of a running contract was kept out of the world");
            defeat(helper, paid, "hill_camp");
            helper.assertTrue(woods.isAlive() && !woods.isRemoved(), "a camp went before the contract ended");
            paid.go(0);
            helper.assertTrue(paid.click(paid.issuer()), "the proof wasn't taken");
            paidOnce(helper, paid, 100 + 2 * 30);
            helper.assertTrue(woods.isRemoved() && keptOut(woods), "the other camp of a paid contract stayed");

            // Half the camp is beaten when the time runs out, while somebody else fights the other half.
            List<UUID> hill = group(failed, "hill_camp");
            Mob left = (Mob) level.getEntity(hill.getLast());
            ((LivingEntity) level.getEntity(hill.getFirst())).hurt(level.damageSources().playerAttack(failed.player()), 1000f);
            other.moveTo(left.getX() + 4, left.getY(), left.getZ());
            failed.tick(level.getServer().overworld().getGameTime() + 6001);
            helper.assertTrue(!failed.running() && failed.count(Items.EMERALD) == 0, "late, but not failed");
            helper.assertFalse(left.isRemoved(), "a monster vanished in front of another player");
            helper.assertTrue(keptOut(left), "it comes back with its land");
            spared[0] = left;
            defeat(helper, expired, "woods_camp");
            helper.assertTrue(expired.count(Items.NAME_TAG) == 1, "no proof in the bag");
            expired.player().getInventory().setItem(20, new ItemStack(Items.NAME_TAG));
            expired.tick(expired.plan().deadlineTick() + 1);
            helper.assertTrue(!expired.running() && expired.count(Items.NAME_TAG) == 1 && expired.player().getInventory().getItem(20).is(Items.NAME_TAG),
                    "the proof of an expired contract is still there, or the player's own name tag isn't");
        }).thenIdle(60).thenExecute(() -> {
            helper.assertFalse(spared[0].isRemoved(), "a monster vanished later in front of another player");
            other.moveTo(helper.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)).getCenter());
        }).thenIdle(40).thenExecute(() -> helper.assertTrue(spared[0].isRemoved(), "nobody is beside the spared monster any more, and it is still there")).thenSucceed();
    }

    private static final String MARK = "DynamicContractsId";
    /** An ordinary monster now: nothing of the contract's is on it but its cap. */
    private static void released(GameTestHelper helper, Mob mob) {
        helper.assertTrue(mob.isAlive() && !mob.isRemoved(), "a monster went with something that isn't the contract's");
        helper.assertTrue(!mob.getPersistentData().contains(MARK) && mob.getCustomName() == null, "it still counts as the contract's");
        helper.assertFalse(keptOut(mob), "it won't come back with its land");
    }
    /** One of each: somebody else's armour, a cap of unknown origin as versions before gave it, and only what the contract gave. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aMonsterKeepsWhatIsntTheContracts", timeoutTicks = 400)
    public static void aMonsterKeepsWhatIsntTheContracts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Quest quest = start(helper, "two_camps", -7600, Map.of("hill", 40, "woods", 90), Map.of());
        ItemStack armour = new ItemStack(Items.IRON_CHESTPLATE);
        armour.set(DataComponents.CUSTOM_NAME, Component.literal("Somebody's"));
        ItemStack oldCap = new ItemStack(Items.LEATHER_HELMET);
        oldCap.set(DataComponents.UNBREAKABLE, new Unbreakable(false));
        helper.startSequence().thenWaitUntil(() -> meet(helper, quest, "woods_camp", 90, 1)).thenWaitUntil(() -> meet(helper, quest, "hill_camp", 40, 2)).thenExecute(() -> {
            Mob plain = (Mob) level.getEntity(group(quest, "woods_camp").getFirst());
            Mob armoured = (Mob) level.getEntity(group(quest, "hill_camp").getFirst());
            Mob old = (Mob) level.getEntity(group(quest, "hill_camp").getLast());
            helper.assertTrue(plain.getItemBySlot(EquipmentSlot.HEAD).is(Items.LEATHER_HELMET), "the contract gave no cap, so this proves less");
            helper.assertFalse(armoured.canPickUpLoot(), "it picks things up");
            armoured.setItemSlot(EquipmentSlot.CHEST, armour.copy());
            old.setItemSlot(EquipmentSlot.HEAD, oldCap.copy());
            quest.tick(quest.plan().deadlineTick() + 1);
            helper.assertTrue(!quest.running() && plain.isRemoved(), "the contract isn't over, or a monster with nothing but the contract's cap stayed");
            released(helper, armoured);
            released(helper, old);
            helper.assertTrue(ItemStack.matches(armoured.getItemBySlot(EquipmentSlot.CHEST), armour), "the armour is gone");
            helper.assertTrue(ItemStack.matches(old.getItemBySlot(EquipmentSlot.HEAD), oldCap), "the old cap is gone");
            // No player strikes the blow, so an ordinary monster would keep its armour to itself.
            armoured.hurt(level.damageSources().generic(), 1000f);
            var drops = level.getEntitiesOfClass(ItemEntity.class, armoured.getBoundingBox().inflate(4)).stream().map(ItemEntity::getItem).toList();
            helper.assertTrue(drops.stream().filter(drop -> ItemStack.matches(drop, armour)).count() == 1, "the armour didn't come back whole: " + drops);
            helper.assertTrue(drops.stream().noneMatch(drop -> drop.is(Items.LEATHER_HELMET)), "the contract's cap dropped");
            // An indistinguishable unmarked cap is still foreign gear. Verify the real non-player death path,
            // not just retention on a living mob; it originally occupied the contract's zero-drop-chance slot.
            old.hurt(level.damageSources().generic(), 1000f);
            var oldDrops = level.getEntitiesOfClass(ItemEntity.class, old.getBoundingBox().inflate(4)).stream().map(ItemEntity::getItem).toList();
            helper.assertTrue(oldDrops.stream().filter(drop -> ItemStack.matches(drop, oldCap)).count() == 1,
                    "the unmarked cap didn't come back whole: " + oldDrops);
        }).thenSucceed();
    }

    private static void force(ServerLevel level, int z, boolean on) {
        for (int x = HOME_X - 32; x <= HOME_X + 128; x += 16) for (int dz = -48; dz <= 48; dz += 16) level.setChunkForced(x >> 4, (z + dz) >> 4, on);
    }
    /** The contract ends while its monsters are away with their land. No land is loaded for that, and only the one with something of its own comes back. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "sleepingMonstersKeepWhatIsntTheContracts", timeoutTicks = 4000)
    public static void sleepingMonstersKeepWhatIsntTheContracts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -8000;
        Quest quest = start(helper, "two_camps", z, Map.of("hill", 40, "woods", 90), Map.of());
        ItemStack sword = new ItemStack(Items.GOLDEN_SWORD);
        sword.setDamageValue(7);
        UUID[] ids = {null, null};
        int x = HOME_X + 40;
        helper.startSequence().thenWaitUntil(() -> meet(helper, quest, "hill_camp", 40, 2)).thenExecute(() -> {
            ids[0] = group(quest, "hill_camp").getFirst();
            ids[1] = group(quest, "hill_camp").getLast();
            ((Mob) level.getEntity(ids[0])).setItemSlot(EquipmentSlot.MAINHAND, sword.copy());
            force(level, z, false);
        }).thenWaitUntil(() -> helper.assertTrue(level.getEntity(ids[0]) == null && level.getEntity(ids[1]) == null && !level.hasChunk(x >> 4, z >> 4), "the land is still awake")).thenExecute(() -> {
            int loaded = level.getChunkSource().getLoadedChunksCount();
            quest.tick(quest.plan().deadlineTick() + 1);
            helper.assertFalse(quest.running(), "the contract isn't over");
            helper.assertTrue(level.getChunkSource().getLoadedChunksCount() == loaded && !level.hasChunk(x >> 4, z >> 4), "the end of the contract loaded land");
            force(level, z, true);
        }).thenWaitUntil(() -> helper.assertTrue(level.getEntity(ids[0]) instanceof Mob, "the armed monster isn't back yet")).thenIdle(40).thenExecute(() -> {
            Mob armed = (Mob) level.getEntity(ids[0]);
            released(helper, armed);
            helper.assertTrue(ItemStack.matches(armed.getMainHandItem(), sword), "the sword is gone");
            helper.assertTrue(level.getEntity(ids[1]) == null, "a monster with nothing but the contract's cap came back");
        }).thenSucceed();
    }
    /** Whether the mod refuses this monster when the land it was saved with is loaded. */
    private static boolean keptOut(Mob mob) {
        return NeoForge.EVENT_BUS.post(new EntityJoinLevelEvent(mob, mob.level(), true)).isCanceled();
    }
}
