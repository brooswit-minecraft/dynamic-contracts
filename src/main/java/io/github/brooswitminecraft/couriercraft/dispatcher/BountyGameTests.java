package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.contracts.ContractData;
import io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.ContractOffers;
import io.github.brooswitminecraft.couriercraft.contracts.ContractService;
import io.github.brooswitminecraft.couriercraft.contracts.ContractStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A bounty must be winnable wherever its site falls: on overgrown or snowy ground, out at sea, by day, and in water.
 *
 * <p>Every site is its own piece of open land, far from the test structures and from the other sites. Each test has its
 * own batch, because they change the time of day or the difficulty.
 */
@GameTestHolder(io.github.brooswitminecraft.couriercraft.CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class BountyGameTests {
    private static final int SITE_X = -400, HOME_X = -300;

    private BountyGameTests() {}

    private record Bounty(ServerPlayer player, UUID issuer, ContractStorage storage, long now) {
        ContractInstance active() {
            return storage.journal().active(player.getUUID()).orElseThrow();
        }
        void tick() {
            ContractService.tick(player, now);
        }
        List<LivingEntity> group() {
            List<LivingEntity> found = new ArrayList<>();
            for (UUID id : active().spawned()) if (player.serverLevel().getEntity(id) instanceof LivingEntity living) found.add(living);
            return found;
        }
    }

    private static int ground(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    /** Land that stays loaded, and a player who stands at the site of an accepted bounty. */
    private static Bounty start(GameTestHelper helper, int siteZ) {
        return start(helper, siteZ, 3);
    }

    private static Bounty start(GameTestHelper helper, int siteZ, int count) {
        ServerLevel level = helper.getLevel();
        for (int x = SITE_X - 48; x <= HOME_X + 16; x += 16) for (int z = siteZ - 48; z <= siteZ + 48; z += 16) {
            level.setChunkForced(x >> 4, z >> 4, true);
            level.getChunk(x >> 4, z >> 4);
        }
        ServerPlayer player = GameTestMockPlayers.create(helper);
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles", "delivery_hud"));
        int y = ground(level, SITE_X, siteZ);
        player.moveTo(SITE_X + .5, y, siteZ + .5);
        String dimension = level.dimension().location().toString();
        UUID issuer = UUID.randomUUID();
        var definition = ContractData.current().contracts().get("dynamiccontracts:bounty");
        long now = level.getServer().overworld().getGameTime();
        var plan = ContractInstance.materialize(UUID.randomUUID(), player.getUUID(), definition, Map.of(
                "source", new ContractInstance.Target(dimension, HOME_X, y, siteZ, issuer, 0, 0),
                "site", new ContractInstance.Target(dimension, SITE_X, y, siteZ, null, 0, 0)), now, 1);
        if (count != 3) {
            var steps = new ArrayList<>(plan.steps());
            steps.replaceAll(resolved -> resolved.step().action() != ContractDefinition.Action.SPAWN_ENCOUNTER ? resolved
                    : new ContractInstance.ResolvedStep(new ContractDefinition.Step(resolved.step().action(), resolved.step().target(), resolved.step().item(),
                            count, resolved.step().entity(), resolved.step().radius(), resolved.step().description()), resolved.target()));
            plan = new ContractInstance(plan.id(), plan.player(), plan.definition(), plan.title(), plan.acceptedTick(), plan.deadlineTick(), plan.reward(),
                    plan.difficulty(), steps, 0, List.of(), Set.of(), plan.scoring(), plan.acceptedRank(), plan.plannedDistance());
        }
        helper.assertTrue(ContractService.accept(player, new ContractOffers.Offer(plan, 0, definition.description(), definition.deadlineTicks())), "accept");
        return new Bounty(player, issuer, ContractStorage.of(level.getServer()), now);
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bountyOvergrown", timeoutTicks = 200)
    public static void bountyGroupStandsOnOvergrownAndSnowyGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -400;
        Bounty bounty = start(helper, z);
        // The three places the group wants: grass, snow a quarter block high, and a fern.
        List<BlockPos> wanted = new ArrayList<>();
        for (int n = 0; n < 3; n++) wanted.add(new BlockPos(SITE_X - 6 + 3 * n, ground(level, SITE_X - 6 + 3 * n, z - 6), z - 6));
        level.setBlockAndUpdate(wanted.get(0), Blocks.SHORT_GRASS.defaultBlockState());
        level.setBlockAndUpdate(wanted.get(1), Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3));
        level.setBlockAndUpdate(wanted.get(2), Blocks.FERN.defaultBlockState());
        bounty.tick();
        helper.succeedWhen(() -> {
            if (bounty.active().spawned().isEmpty()) bounty.tick();
            helper.assertTrue(bounty.group().size() == 3, "plants or snow kept the marked group away");
            for (int n = 0; n < 3; n++) helper.assertTrue(bounty.group().get(n).blockPosition().distManhattan(wanted.get(n)) <= 4,
                    "actor " + n + " stands far from its place: " + bounty.group().get(n).blockPosition());
        });
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bountyAtSea", timeoutTicks = 400)
    public static void bountySiteAtSeaMovesToDryGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -800;
        Bounty bounty = start(helper, z);
        int sea = 24;
        for (int x = SITE_X - sea; x <= SITE_X + sea; x++) for (int dz = -sea; dz <= sea; dz++)
            level.setBlock(new BlockPos(x, ground(level, x, z + dz) - 1, z + dz), Blocks.WATER.defaultBlockState(), 2);
        ContractInstance accepted = bounty.active();
        bounty.tick();
        helper.succeedWhen(() -> {
            ContractInstance now = bounty.active();
            var site = now.current().target();
            if (now.spawned().isEmpty()) {
                bounty.player().moveTo(site.x() + .5, ground(level, site.x(), site.z()), site.z() + .5);
                bounty.tick();
            }
            now = bounty.active();
            site = now.current().target();
            helper.assertTrue(bounty.group().size() == 3, "a site at sea never gave its group");
            helper.assertTrue(site.x() > SITE_X && site.x() < HOME_X && site.z() == z, "the site did not move toward the way back: " + site);
            helper.assertTrue(now.reward() == accepted.reward() && now.deadlineTick() == accepted.deadlineTick()
                    && java.util.Objects.equals(now.plannedDistance(), accepted.plannedDistance()), "moving the site changed pay, deadline or score");
            for (LivingEntity actor : bounty.group()) helper.assertTrue(level.getFluidState(actor.blockPosition()).isEmpty()
                    && level.getFluidState(actor.blockPosition().below()).isEmpty(), "an actor was put on water");
        });
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bountyDaylight", timeoutTicks = 600)
    public static void daylightAndWaterLeaveTheMarkedGroupToThePlayer(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -1200;
        level.setDayTime(6000);
        Bounty bounty = start(helper, z);
        bounty.tick();
        // The control: the same monster without a mark, under the same sky.
        Zombie ordinary = EntityType.ZOMBIE.create(level);
        ordinary.moveTo(SITE_X + 10.5, ground(level, SITE_X + 10, z + 10), z + 10.5, 0, 0);
        ordinary.setPersistenceRequired();
        level.addFreshEntity(ordinary);
        boolean[] burned = {false};
        helper.succeedWhen(() -> {
            if (bounty.active().spawned().isEmpty()) bounty.tick();
            burned[0] |= ordinary.isOnFire() || !ordinary.isAlive();
            helper.assertTrue(burned[0], "the ordinary zombie never burned, so this proves nothing");
            var group = bounty.group();
            helper.assertTrue(group.size() == 3 && group.stream().allMatch(actor -> actor.isAlive() && !actor.isOnFire()), "daylight reached the marked group");
            helper.assertTrue(EventHooks.canLivingConvert(ordinary, EntityType.DROWNED, timer -> {}), "ordinary zombies must still turn into drowned");
            helper.assertTrue(group.stream().noneMatch(actor -> EventHooks.canLivingConvert(actor, EntityType.DROWNED, timer -> {})),
                    "a marked zombie would turn into a drowned that no contract knows");
            for (LivingEntity actor : group) actor.hurt(level.damageSources().playerAttack(bounty.player()), 1000f);
            helper.assertTrue(bounty.active().allDefeated(), "kills not counted");
            helper.assertTrue(level.getEntitiesOfClass(ItemEntity.class, new AABB(bounty.player().blockPosition()).inflate(40),
                    item -> item.getItem().is(Items.LEATHER_HELMET)).isEmpty(), "the group dropped its caps");
        });
    }

    /** An earlier try can have left members of the group behind, for example when the server stopped between two saves. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bountySixteen", timeoutTicks = 200)
    public static void sixteenStandApartAlsoFromMembersAlreadyThere(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -1600;
        Bounty bounty = start(helper, z, 16);
        ContractInstance accepted = bounty.active();
        // The last two members already stand exactly where the first and the sixth want to be.
        List<Zombie> early = new ArrayList<>();
        for (int[] there : new int[][]{{14, SITE_X - 6, z - 6}, {15, SITE_X - 3, z - 3}}) {
            Zombie member = EntityType.ZOMBIE.create(level);
            member.setUUID(UUID.nameUUIDFromBytes((accepted.id() + ":encounter:" + there[0]).getBytes(StandardCharsets.UTF_8)));
            member.getPersistentData().putUUID("DynamicContractsId", accepted.id());
            member.moveTo(there[1] + .5, ground(level, there[1], there[2]), there[2] + .5, 0, 0);
            member.setNoAi(true);
            member.setPersistenceRequired();
            member.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            level.addFreshEntity(member);
            early.add(member);
        }
        helper.startSequence().thenWaitUntil(() -> {
            if (bounty.active().spawned().isEmpty()) {
                helper.assertTrue(early.stream().allMatch(member -> level.getEntity(member.getUUID()) == member), "the early members are not in the world yet");
                bounty.tick();
            }
            helper.assertTrue(bounty.group().size() == 16, "not the whole group of sixteen: " + bounty.group().size());
        }).thenExecute(() -> {
            List<LivingEntity> group = bounty.group();
            helper.assertTrue(group.containsAll(early), "the early members were left out");
            for (int a = 0; a < 16; a++) for (int b = 0; b < a; b++) {
                BlockPos one = group.get(a).blockPosition(), other = group.get(b).blockPosition();
                helper.assertTrue(Math.abs(one.getX() - other.getX()) >= 2 || Math.abs(one.getZ() - other.getZ()) >= 2,
                        "members " + a + " and " + b + " overlap at " + one + " and " + other);
            }
        }).thenSucceed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bountyLostProof", timeoutTicks = 200)
    public static void aLostProofComesBackOnceAtTheSiteAndPaysOnce(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int z = -2000;
        Bounty bounty = start(helper, z);
        helper.startSequence().thenWaitUntil(() -> {
            if (bounty.active().spawned().isEmpty()) bounty.tick();
            helper.assertTrue(bounty.group().size() == 3, "no group yet");
        }).thenExecute(() -> {
            // From here on everything happens within one tick, so nobody picks anything up in between.
            ServerPlayer player = bounty.player();
            ContractInstance fight = bounty.active();
            for (LivingEntity actor : bounty.group()) actor.hurt(level.damageSources().playerAttack(player), 1000f);
            bounty.tick();
            helper.assertTrue(bounty.active().current().step().action() == ContractDefinition.Action.RETURN_PROOF, "kills not counted");
            var dropped = level.getEntitiesOfClass(ItemEntity.class, new AABB(player.blockPosition()).inflate(40), item -> item.getItem().is(Items.NAME_TAG));
            helper.assertTrue(dropped.size() == 1, "expected one dropped proof, found " + dropped.size());
            bounty.tick();
            helper.assertTrue(count(player, Items.NAME_TAG) == 0, "a second proof while the first still lies there");

            // What despawning, fire and the void all come to.
            dropped.getFirst().discard();
            player.moveTo(HOME_X + .5, player.getY(), z + .5);
            bounty.tick();
            helper.assertTrue(count(player, Items.NAME_TAG) == 0, "a replacement away from the marked site");
            helper.assertTrue(ContractService.interact(player, bounty.issuer(), player.blockPosition())
                    && bounty.active().current().step().action() == ContractDefinition.Action.RETURN_PROOF, "the issuer went on without a proof");
            player.moveTo(SITE_X + .5, player.getY(), z + .5);
            for (int slot = 0; slot < 36; slot++) player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
            bounty.tick();
            helper.assertTrue(count(player, Items.NAME_TAG) == 0, "a replacement without room for it");
            for (int slot = 0; slot < 36; slot++) player.getInventory().setItem(slot, ItemStack.EMPTY);
            bounty.tick();
            bounty.tick();
            helper.assertTrue(count(player, Items.NAME_TAG) == 1, "expected one replacement, found " + count(player, Items.NAME_TAG));

            // Putting it aside gives no further one.
            int at = player.getInventory().findSlotMatchingItem(player.getInventory().items.stream().filter(item -> item.is(Items.NAME_TAG)).findFirst().orElseThrow());
            ItemStack replacement = player.getInventory().removeItemNoUpdate(at);
            bounty.tick();
            helper.assertTrue(count(player, Items.NAME_TAG) == 0, "a second replacement");
            player.getInventory().setItem(at, replacement);

            helper.assertTrue(ContractService.interact(player, bounty.issuer(), player.blockPosition()), "the issuer refused the replacement");
            bounty.tick();
            helper.assertTrue(bounty.storage().journal().active(player.getUUID()).isEmpty(), "the contract did not finish");
            helper.assertTrue(count(player, Items.EMERALD) == fight.reward() && count(player, Items.NAME_TAG) == 0, "paid " + count(player, Items.EMERALD) + " of " + fight.reward());
            ContractService.interact(player, bounty.issuer(), player.blockPosition());
            bounty.tick();
            helper.assertTrue(count(player, Items.EMERALD) == fight.reward(), "paid twice");
        }).thenSucceed();
    }

    private static int count(ServerPlayer player, net.minecraft.world.item.Item item) {
        return player.getInventory().items.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "bountyPeaceful")
    public static void peacefulOffersNoBounty(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = GameTestMockPlayers.create(helper);
        var role = ContractData.current().roles().get("dynamiccontracts:dispatcher");
        var origin = new ContractOffers.Origin(UUID.randomUUID(), helper.absolutePos(new BlockPos(2, 2, 2)), role.profession());
        Difficulty before = level.getDifficulty();
        try {
            level.getServer().setDifficulty(Difficulty.NORMAL, true);
            helper.assertTrue(offers(player, level, origin, role).contains("dynamiccontracts:bounty"), "no bounty on Normal, so this proves nothing");
            level.getServer().setDifficulty(Difficulty.PEACEFUL, true);
            var peaceful = offers(player, level, origin, role);
            helper.assertFalse(peaceful.contains("dynamiccontracts:bounty"), "Peaceful offers a bounty that nobody can finish");
            helper.assertTrue(peaceful.contains("dynamiccontracts:local_circuit"), "Peaceful lost the other contracts");
        } finally {
            level.getServer().setDifficulty(before, true);
        }
        helper.succeed();
    }

    private static List<String> offers(ServerPlayer player, ServerLevel level, ContractOffers.Origin origin,
            io.github.brooswitminecraft.couriercraft.contracts.ContractCatalog.Role role) {
        return ContractOffers.generate(player, level, origin, role).stream().map(offer -> offer.plan().definition()).toList();
    }
}
