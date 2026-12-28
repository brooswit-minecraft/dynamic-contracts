package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import io.github.brooswitminecraft.couriercraft.contracts.ContractCatalog;
import io.github.brooswitminecraft.couriercraft.contracts.ContractData;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.ContractOffers;
import io.github.brooswitminecraft.couriercraft.contracts.ContractService;
import io.github.brooswitminecraft.couriercraft.contracts.ContractStorage;
import io.github.brooswitminecraft.couriercraft.contracts.ContractsMenu;
import io.github.brooswitminecraft.couriercraft.dispatcher.VillagePlacementService.Ground;

import com.mojang.serialization.MapCodec;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.tags.BiomeTags;
import net.minecraft.core.QuartPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Jobs to the places where the world's grid allows a village: which place it is, that it stays the same, and what
 * opening a board costs. Against land the game really generates, and with jobs that were accepted earlier.
 *
 * <p>The GameTest server's own world is flat plains with structures off. {@code natural_land} is a
 * second dimension of the same test world with ordinary terrain and biomes; it exists in
 * development runs only (see {@code src/gametest}). Tests that need villages switch the server's
 * "generate structures" on while they make land, so the game's own generator starts and builds them.
 *
 * <p>The test server runs its ticks without pause, while land and entities still load at the machine's
 * own speed. So a test that waits for either has a tick limit far above what the wait needs.
 */
@GameTestHolder(CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class NextVillageGameTests {
    static final String NEIGHBOR = "dynamiccontracts:neighbor_courier", REGIONAL = "dynamiccontracts:regional_courier";
    static final ContractCatalog.Role COURIER = new ContractCatalog.Role("test", "minecraft:none", "", List.of(NEIGHBOR, REGIONAL));

    private NextVillageGameTests() {}

    /**
     * Every rank has exactly its own ring of places, at the generator's own coordinates and in an order that never changes,
     * and its jobs lead to the first of them that isn't ocean. What ocean is, the land says that the game then makes there.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 400,
            batch = "aRankLeadsToItsOwnRingAndSkipsOcean")
    public static void aRankLeadsToItsOwnRingAndSkipsOcean(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        int neighbor = 0, regional = 0, skipped = 0, looked = 0, oceans = 0;
        Set<List<RegionCoord>> orders = new LinkedHashSet<>();
        for (int rank = 1; rank <= 5; rank++) {
            ServerPlayer player = courier(helper, rank);
            for (int board = 0; board < 6; board++) {
                BlockPos at = board(board);
                var origin = new ContractOffers.Origin(new UUID(board, rank), at, "test");
                List<PredictedVillage> ring = VillagePlacementService.sitesInRing(land, at, rank);
                int n = rank;
                helper.assertTrue(ring.size() == 8 * n && ring.stream().allMatch(place -> place.ring() == n), "rank " + n + " has " + ring);
                Set<ChunkPos> places = new LinkedHashSet<>(chunks(ring)), all = new LinkedHashSet<>();
                VillagePlacementService.findPredictedVillages(land, at, 5, 1000, 0).stream().filter(place -> place.ring() == n)
                        .forEach(place -> all.add(new ChunkPos(place.targetBlockPos())));
                helper.assertTrue(places.size() == 8 * n && places.equals(all), "not the generator's places in ring " + n + ": " + places + " instead of " + all);
                orders.add(steps(ring));

                // The control: the biomes the game itself writes into the land it makes there.
                List<ChunkPos> dry = new ArrayList<>();
                for (ChunkPos place : chunks(ring)) {
                    if (dry.size() == 2) {
                        break;
                    }
                    helper.assertFalse(land.hasChunk(place.x, place.z), "the place is made already");
                    Ground ground = VillagePlacementService.ground(land, ring.get(chunks(ring).indexOf(place)));
                    helper.assertFalse(land.hasChunk(place.x, place.z), "looking at a place made its land");
                    boolean ocean = land.getChunk(place.x, place.z, ChunkStatus.BIOMES, true).getNoiseBiome(
                            QuartPos.fromBlock(place.getMiddleBlockX()), QuartPos.fromBlock(land.getMaxBuildHeight() - 1), QuartPos.fromBlock(place.getMiddleBlockZ())).is(BiomeTags.IS_OCEAN);
                    helper.assertTrue(ground == (ocean ? Ground.OCEAN : Ground.LAND), place + " is said to be " + ground + ", and the game makes ocean there: " + ocean);
                    looked++;
                    if (ocean) {
                        oceans++;
                    } else {
                        dry.add(place);
                    }
                }
                for (var offer : ContractOffers.generate(player, land, origin, COURIER)) {
                    List<ChunkPos> to = offer.plan().steps().stream().map(ContractInstance.ResolvedStep::target)
                            .filter(target -> !origin.id().equals(target.participant())).map(NextVillageGameTests::chunk).distinct().toList();
                    boolean next = offer.plan().definition().equals(NEIGHBOR);
                    helper.assertTrue(next ? to.equals(dry.subList(0, 1)) : Set.copyOf(to).equals(Set.copyOf(dry)), "a rank " + n + " job leads to " + to + " instead of " + dry);
                    if (next) neighbor++; else regional++;
                }
                skipped += chunks(ring).getFirst().equals(dry.isEmpty() ? null : dry.getFirst()) ? 0 : 1;
            }
        }
        CourierCraftMod.LOGGER.info("RESULT rings: 30 boards at ranks 1 to 5, {} neighbor and {} regional jobs, all in the rank's own ring; {} places compared with the biomes the game made there, {} of them ocean; {} boards passed over ocean first",
                neighbor, regional, looked, oceans, skipped);
        helper.assertTrue(orders.size() == 30, "every region and rank must have an order of its own");
        helper.assertTrue(neighbor == 24 && regional == 18, neighbor + " neighbor and " + regional + " regional jobs");
        helper.assertTrue(skipped > 0, "no board had ocean in front, so nothing shows that it is passed over");
        helper.succeed();
    }

    /** The first place that isn't ocean is taken and no other: ocean passes the turn on, a place that can't be told doesn't, and a ring of nothing but ocean gives no job. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "onlyOceanPassesTheTurnOn")
    public static void onlyOceanPassesTheTurnOn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = courier(helper, 3);
        var origin = new ContractOffers.Origin(new UUID(3, 3), farOff(level), "test");
        List<ChunkPos> ring = chunks(VillagePlacementService.sitesInRing(level, origin.home(), 3));
        List<ChunkPos> asked = new ArrayList<>();
        var offers = ContractOffers.generate(player, level, origin, COURIER, place -> {
            ChunkPos chunk = new ChunkPos(place.targetBlockPos());
            asked.add(chunk);
            return ring.indexOf(chunk) < 3 || ring.indexOf(chunk) == 4 ? Ground.OCEAN : Ground.LAND;
        });
        helper.assertTrue(offers.size() == 2, "expected both jobs: " + offers);
        for (var offer : offers) {
            var to = offer.plan().steps().stream().map(step -> chunk(step.target())).filter(ring::contains).distinct().toList();
            helper.assertTrue(Set.copyOf(to).equals(offer.plan().definition().equals(NEIGHBOR) ? Set.of(ring.get(3)) : Set.of(ring.get(3), ring.get(5))), "wrong places: " + to + " of " + ring);
        }
        helper.assertTrue(asked.subList(0, 4).equals(ring.subList(0, 4)), "not asked in order: " + asked);
        asked.clear();
        helper.assertTrue(ContractOffers.generate(player, level, origin, COURIER, place -> {
            asked.add(new ChunkPos(place.targetBlockPos()));
            return Ground.OCEAN;
        }).isEmpty(), "a job though all around is ocean");
        helper.assertTrue(asked.size() == 48 && Set.copyOf(asked).equals(Set.copyOf(ring)), "another rank's place was asked about: " + asked);
        helper.assertTrue(ContractOffers.generate(player, level, origin, COURIER, place ->
                new ChunkPos(place.targetBlockPos()).equals(ring.getFirst()) ? Ground.UNKNOWN : Ground.LAND).isEmpty(), "another place took the turn of one that can't be told");
        helper.succeed();
    }

    /** The same villager sends to the same places at every opening, on every day, before and after the land there is made, and after everything but the save is forgotten. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 400,
            batch = "aDestinationNeverChanges")
    public static void aDestinationNeverChanges(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = courier(helper, 3);
        var clock = (ServerLevelData) land.getServer().overworld().getLevelData();
        long time = clock.getGameTime();
        boolean before = structures(land.getServer(), true);
        int jobs = 0;
        try {
            for (int n = 0; n < 6; n++) {
                var origin = new ContractOffers.Origin(new UUID(60 + n, 1), new BlockPos(n * 8000, 80, 30_000), "test");
                Map<String, List<ContractInstance.Target>> first = destinations(player, land, origin);
                jobs += first.size();
                for (int day = 1; day <= 5; day++) {
                    clock.setGameTime(time + day * 24_000L);
                    helper.assertTrue(destinations(player, land, origin).equals(first), "other places on day " + day);
                }
                clock.setGameTime(time);
                // Whatever the land turns out to hold, with a village or without one, it is still the place.
                first.values().stream().flatMap(List::stream).map(NextVillageGameTests::chunk).distinct().forEach(place -> land.getChunk(place.x, place.z));
                helper.assertTrue(destinations(player, land, origin).equals(first), "other places once the land is there");
                VillageSites saved = VillageSites.load(VillageSites.of(land).save(new CompoundTag(), land.registryAccess()), land.registryAccess());
                forget(land);
                helper.assertTrue(destinations(player, land, origin).equals(first), "other places when they are looked at anew");
                forget(land);
                land.getDataStorage().set(VillageSites.NAME, saved);
                long examined = VillagePlacementService.examined();
                helper.assertTrue(destinations(player, land, origin).equals(first) && VillagePlacementService.examined() == examined, "other places, or another look, with the saved answers");
            }
        } finally {
            clock.setGameTime(time);
            structures(land.getServer(), before);
        }
        helper.assertTrue(jobs == 12, jobs + " jobs instead of 12");
        // The first answer counts for good, in memory and in the save. No answer is not kept.
        VillageSites sites = new VillageSites();
        ChunkPos wet = new ChunkPos(-7, 12), dry = new ChunkPos(40, -3), unclear = new ChunkPos(1, 1);
        helper.assertTrue(sites.keep(wet, Ground.OCEAN) == Ground.OCEAN && sites.keep(dry, Ground.LAND) == Ground.LAND && sites.keep(unclear, Ground.UNKNOWN) == Ground.UNKNOWN, "keep");
        for (VillageSites kept : List.of(sites, VillageSites.load(sites.save(new CompoundTag(), land.registryAccess()), land.registryAccess()))) {
            helper.assertTrue(kept.at(wet) == Ground.OCEAN && kept.at(dry) == Ground.LAND && kept.at(unclear) == null, "a kept answer is lost");
            helper.assertTrue(kept.keep(wet, Ground.LAND) == Ground.OCEAN && kept.keep(dry, Ground.OCEAN) == Ground.LAND, "a kept answer changed");
        }
        helper.succeed();
    }

    /** Whoever works in a region sends couriers of one rank to the same places as everybody else there, also after a save, and the next region has its own order. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 400,
            batch = "everybodyInARegionSharesARoute")
    public static void everybodyInARegionSharesARoute(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        int region = 34 * 16, jobs = 0;
        for (int rank = 2; rank <= 5; rank++) {
            ServerPlayer player = courier(helper, rank);
            for (int n = 0; n < 4; n++) {
                // Two villagers with workplaces in opposite corners of one region, and one just across its edge.
                BlockPos corner = new BlockPos((100 + 15 * n) * region, 80, 200 * region);
                Villager one = worker(helper, land, corner.offset(3, 0, 5)), two = worker(helper, land, corner.offset(region - 4, 9, region - 2)), across = worker(helper, land, corner.offset(region, 0, 5));
                helper.assertFalse(one.getUUID().equals(two.getUUID()), "one villager twice");
                List<PredictedVillage> ring = VillagePlacementService.sitesInRing(land, ContractOffers.home(one, land), rank);
                helper.assertTrue(chunks(ring).equals(chunks(VillagePlacementService.sitesInRing(land, ContractOffers.home(two, land), rank))), "two villagers of one region have different orders");
                helper.assertFalse(steps(ring).equals(steps(VillagePlacementService.sitesInRing(land, ContractOffers.home(across, land), rank))), "the next region has the same order");
                Map<String, List<ChunkPos>> route = route(player, land, one);
                helper.assertTrue(route.size() == (rank == 2 ? 1 : 2), "jobs are missing: " + route);
                helper.assertTrue(route(player, land, two).equals(route), "two villagers of one region send to different places");
                jobs += route.size();

                // As after a restart: the villagers come out of their save, first with the saved answers, then with none.
                Villager oneAgain = reload(land, one), twoAgain = reload(land, two);
                VillageSites saved = VillageSites.load(VillageSites.of(land).save(new CompoundTag(), land.registryAccess()), land.registryAccess());
                forget(land);
                land.getDataStorage().set(VillageSites.NAME, saved);
                helper.assertTrue(route(player, land, twoAgain).equals(route) && route(player, land, oneAgain).equals(route), "another route after a save");
                forget(land);
                helper.assertTrue(route(player, land, twoAgain).equals(route) && route(player, land, oneAgain).equals(route), "another route when the places are looked at anew");
            }
        }
        CourierCraftMod.LOGGER.info("RESULT one route for a region: 16 pairs of villagers at ranks 2 to 5, {} jobs, each pair to the same places, also after a save", jobs);
        helper.succeed();
    }

    /** A villager's places hang on where it belongs, not on where it stands: its workplace, or where it was first asked. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aWalkingVillagerKeepsItsPlaces")
    public static void aWalkingVillagerKeepsItsPlaces(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // On both sides of a region's edge, so that a few steps lead into the next one.
        BlockPos west = new BlockPos(34 * 16 * 40 - 3, 80, 34 * 16 * 40 + 100), east = west.east(8);
        Villager villager = EntityType.VILLAGER.create(level);
        helper.assertTrue(villager != null, "no villager");
        villager.moveTo(west.getCenter());
        helper.assertTrue(ContractOffers.home(villager, level).equals(west), "not at home where it was first asked");
        var places = chunks(VillagePlacementService.sitesInRing(level, west, 2));
        helper.assertFalse(places.equals(chunks(VillagePlacementService.sitesInRing(level, east, 2))), "the two spots don't lie in different regions");
        villager.moveTo(east.getCenter());
        helper.assertTrue(ContractOffers.home(villager, level).equals(west), "a few steps moved its home");
        CompoundTag saved = villager.saveWithoutId(new CompoundTag());
        Villager again = EntityType.VILLAGER.create(level);
        again.load(saved);
        helper.assertTrue(ContractOffers.home(again, level).equals(west), "its home is lost in a save");
        BlockPos work = east.north(5);
        again.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), work));
        helper.assertTrue(ContractOffers.home(again, level).equals(work), "not at home at its workplace");
        again.getBrain().eraseMemory(MemoryModuleType.JOB_SITE);
        helper.assertTrue(ContractOffers.home(again, level).equals(work), "losing its workplace moved its home");
        BlockPos far = east.east(1000);
        again.moveTo(far.getCenter());
        helper.assertTrue(ContractOffers.home(again, level).equals(far), "still at home where it was taken away from");
        helper.succeed();
    }

    /** A world with structures switched off never has a village, and its places are destinations all the same; nothing is made or loaded to find them. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 200,
            batch = "aPlaceWithoutAVillageIsADestinationToo")
    public static void aPlaceWithoutAVillageIsADestinationToo(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = courier(helper, 2);
        var origin = new ContractOffers.Origin(new UUID(4, 4), farOff(level), "test");
        boolean before = structures(level.getServer(), false);
        try {
            var places = destinations(player, level, origin);
            helper.assertTrue(places.size() == 1, "no job to an empty place");
            ChunkPos to = chunk(places.get(NEIGHBOR).getFirst());
            helper.assertTrue(to.equals(chunks(VillagePlacementService.sitesInRing(level, origin.home(), 2)).getFirst()), "not its first place");
            helper.assertFalse(level.hasChunk(to.x, to.z), "the place was loaded");
            level.getChunk(to.x, to.z);
            helper.assertTrue(startedVillage(level, to).isEmpty(), "a village with structures off");
            helper.assertTrue(destinations(player, level, origin).equals(places), "another place once the first turned out to be empty");
        } finally {
            structures(level.getServer(), before);
        }
        helper.succeed();
    }

    /** One offered job from the board to a village the generator built, handed to somebody who lives there. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 20_000,
            batch = "aJobToAGeneratedVillageIsDeliveredAndPaidOnce")
    public static void aJobToAGeneratedVillageIsDeliveredAndPaidOnce(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = courier(helper, 2);
        ContractOffers.Offer offer = null;
        ContractOffers.Origin origin = null;
        StructureStart village = null;
        List<ChunkPos> ground;
        boolean before = structures(land.getServer(), true);
        try {
            // The boards of the other test stay out of this: its land is already generated in part.
            for (int board = 20; board < 60 && village == null; board++) {
                origin = new ContractOffers.Origin(new UUID(board, 0), board(board), "test");
                offer = ContractOffers.generate(player, land, origin, COURIER).stream().filter(o -> o.plan().definition().equals(NEIGHBOR)).findFirst().orElse(null);
                if (offer == null) {
                    continue;
                }
                ChunkPos at = chunk(offer.plan().steps().get(1).target());
                StructureStart start = startedVillage(land, at).orElse(null);
                if (start == null) {
                    continue;
                }
                // The game builds some villages abandoned; those have nobody to take a parcel.
                String pieces = start.getPieces().toString();
                if (!pieces.contains("zombie") && pieces.contains("villagers/unemployed")) {
                    village = start;
                }
            }
            helper.assertTrue(village != null, "no inhabited village among 40 boards");
            ground = build(land, village);
        } finally {
            structures(land.getServer(), before);
        }
        var issuer = origin;
        var target = offer.plan().steps().get(1).target();
        BlockPos center = new BlockPos(target.x(), target.y(), target.z());
        helper.assertTrue(ContractService.accept(player, offer), "accept");
        var storage = ContractStorage.of(land.getServer());
        UUID job = storage.journal().active(player.getUUID()).orElseThrow().id();
        int completed = storage.journal().completed(player.getUUID()).size();
        in(land, player, issuer.pos(), () -> helper.assertTrue(ContractService.interact(player, issuer.id(), issuer.pos()), "pickup"));
        helper.startSequence().thenWaitUntil(() -> {
            in(land, player, center, () -> ContractService.tick(player, now(land)));
            var active = storage.journal().active(player.getUUID()).orElseThrow();
            helper.assertTrue(active.cursor() == 2 && active.current().target().participant() != null, "nobody in the village takes the parcel yet");
        }).thenExecute(() -> {
            var active = storage.journal().active(player.getUUID()).orElseThrow();
            helper.assertTrue(reopen(land, storage).journal().active(player.getUUID()).equals(Optional.of(active)), "the job changed in a save");
            var somebody = land.getEntity(active.current().target().participant());
            helper.assertTrue(somebody instanceof Villager, "the recipient is no villager");
            helper.assertTrue(land.structureManager().getStructureWithPieceAt(somebody.blockPosition(), StructureTags.VILLAGE).isValid()
                    || land.isVillage(somebody.blockPosition()), "the recipient does not live in the village");
            ContractService.rewards(player, storage);
            int purse = emeralds(player);
            in(land, player, somebody.blockPosition(), () -> {
                helper.assertTrue(ContractService.interact(player, somebody.getUUID(), somebody.blockPosition()), "delivery");
                ContractService.tick(player, now(land));
            });
            ContractService.rewards(player, storage);
            helper.assertTrue(storage.journal().active(player.getUUID()).isEmpty() && storage.journal().completed(player.getUUID()).size() == completed + 1, "not completed exactly once");
            var score = storage.journal().scoreFor(job).orElseThrow();
            helper.assertTrue(score.score() == active.scoring().score(active, score.completedTick()), "wrong score");
            helper.assertTrue(emeralds(player) - purse == active.reward(), "paid " + (emeralds(player) - purse) + " instead of " + active.reward());
            CourierCraftMod.LOGGER.info("RESULT delivery to a generated village: {} blocks, score {}, {} emeralds", active.plannedDistance(), score.score(), active.reward());
            ground.forEach(c -> land.setChunkForced(c.x, c.z, false));
        }).thenSucceed();
    }

    /**
     * A job accepted before this rule, to a place without a village, exactly as versions up to 0.1.0-beta.3 saved it:
     * it stays as it was, keeps waiting there, can still be finished by a real villager, and otherwise ends at its deadline.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 20_000,
            batch = "aJobAcceptedToAnEmptyPlaceBeforeStaysAsItWas")
    public static void aJobAcceptedToAnEmptyPlaceBeforeStaysAsItWas(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos home = helper.absolutePos(new BlockPos(2, 2, 2));
        PredictedVillage place = VillagePlacementService.findPredictedVillages(level, farOff(level).atY(home.getY()), 1, 1, 0).getFirst();
        ChunkPos chunk = new ChunkPos(place.targetBlockPos());
        level.setChunkForced(chunk.x, chunk.z, true);
        level.getChunk(chunk.x, chunk.z);
        BlockPos empty = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, place.targetBlockPos());

        ServerPlayer finisher = courier(helper, 1), waiter = courier(helper, 1);
        UUID issuer = UUID.randomUUID();
        long accepted = now(level);
        List<String> saved = List.of(saved(finisher, issuer, home, empty, accepted), saved(waiter, issuer, home, empty, accepted));
        CompoundTag file = new CompoundTag();
        ListTag active = new ListTag();
        saved.forEach(json -> active.add(StringTag.valueOf(json)));
        file.putInt("Schema", 2);
        file.put("Active", active);
        file.put("Completed", new ListTag());
        file.put("Scores", new ListTag());
        ContractStorage old = ContractStorage.load(file, level.registryAccess());
        ListTag written = old.save(new CompoundTag(), level.registryAccess()).getList("Active", Tag.TAG_STRING);
        Set<String> again = new LinkedHashSet<>();
        for (int i = 0; i < written.size(); i++) {
            again.add(written.getString(i));
        }
        helper.assertTrue(again.equals(Set.copyOf(saved)), "saving an old job again changed it: " + again);

        var storage = ContractStorage.of(level.getServer());
        for (ServerPlayer player : List.of(finisher, waiter)) {
            helper.assertTrue(storage.journal().accept(old.journal().active(player.getUUID()).orElseThrow()), "the old job was not taken over");
            player.moveTo(home.getCenter());
            helper.assertTrue(ContractService.interact(player, issuer, home), "pickup");
            player.moveTo(empty.getCenter());
        }
        helper.assertTrue(startedVillage(level, chunk).isEmpty(), "the place must have no village");
        helper.startSequence().thenExecute(() -> {
            for (ServerPlayer player : List.of(finisher, waiter)) {
                ContractService.tick(player, now(level));
                ContractService.tick(player, now(level));
                var job = storage.journal().active(player.getUUID()).orElseThrow();
                helper.assertTrue(job.cursor() == 2 && job.steps().equals(old.journal().active(player.getUUID()).orElseThrow().steps()),
                        "the old job must wait at its own place, unchanged");
                helper.assertTrue(reopen(level, storage).journal().active(player.getUUID()).equals(Optional.of(job)), "the waiting job changed in a save");
            }
            // At its deadline it is still open; after it, it ends without score or pay and the board is free again.
            var job = storage.journal().active(waiter.getUUID()).orElseThrow();
            ContractService.tick(waiter, job.deadlineTick());
            helper.assertTrue(storage.journal().active(waiter.getUUID()).equals(Optional.of(job)), "ended before its deadline");
            ContractService.tick(waiter, job.deadlineTick() + 1);
            helper.assertTrue(storage.journal().active(waiter.getUUID()).isEmpty() && storage.journal().completed(waiter.getUUID()).isEmpty()
                    && storage.journal().scoreFor(job.id()).isEmpty() && emeralds(waiter) == 0, "an expired job must leave nothing behind");
            helper.assertTrue(storage.journal().accept(ContractInstance.materialize(UUID.randomUUID(), waiter.getUUID(), ContractData.current().contracts().get(NEIGHBOR),
                    Map.of("source", job.steps().getFirst().target(), "recipient", job.steps().getFirst().target()), now(level), 2)), "no new job after the old one ended");
            // Somebody settles at the empty place: a villager with a taken workplace, as players bring them.
            BlockPos work = empty.east(2);
            level.setBlockAndUpdate(work, Blocks.LECTERN.defaultBlockState());
            var lectern = level.registryAccess().registryOrThrow(Registries.POINT_OF_INTEREST_TYPE).getHolderOrThrow(PoiTypes.LIBRARIAN);
            if (level.getPoiManager().getType(work).isEmpty()) {
                level.getPoiManager().add(work, lectern);
            }
            level.getPoiManager().take(h -> h.is(PoiTypes.LIBRARIAN), (h, q) -> q.equals(work), work, 2);
            helper.assertTrue(EntityType.VILLAGER.spawn(level, empty, MobSpawnType.COMMAND) != null, "no villager");
        }).thenWaitUntil(() -> {
            ContractService.tick(finisher, now(level));
            helper.assertTrue(storage.journal().active(finisher.getUUID()).orElseThrow().current().target().participant() != null, "the settler is not found yet");
        }).thenExecute(() -> {
            var job = storage.journal().active(finisher.getUUID()).orElseThrow();
            var settler = level.getEntity(job.current().target().participant());
            helper.assertTrue(settler != null, "the settler is gone");
            finisher.moveTo(settler.position());
            helper.assertTrue(ContractService.interact(finisher, settler.getUUID(), settler.blockPosition()), "delivery");
            ContractService.tick(finisher, now(level));
            ContractService.rewards(finisher, storage);
            var score = storage.journal().scoreFor(job.id()).orElseThrow();
            helper.assertTrue(storage.journal().completed(finisher.getUUID()).size() == 1 && score.score() == job.scoring().score(job, score.completedTick()), "wrong completion or score");
            helper.assertTrue(emeralds(finisher) == 21, "the old job paid " + emeralds(finisher) + " instead of the 21 it was accepted for");
            level.setChunkForced(chunk.x, chunk.z, false);
        }).thenSucceed();
    }

    /** What finding a new board's jobs takes at the highest rank when somebody waits for every answer, and that the same board needs none of it again. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 400,
            batch = "openingABoardAgainExaminesNothing")
    public static void openingABoardAgainExaminesNothing(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = courier(helper, 5);
        int boards = 10, again = 20;
        long[] first = new long[boards], remembered = new long[boards * again];
        long most = 0, jobs = 0;
        boolean before = structures(land.getServer(), true);
        try {
            for (int n = 0; n < boards; n++) {
                // Too far from each other and from the other tests' boards to share a place.
                var origin = new ContractOffers.Origin(new UUID(80 + n, 0), new BlockPos(n * 8000, 80, 60_000), "test");
                long examined = VillagePlacementService.examined();
                first[n] = open(player, land, origin);
                most = Math.max(most, VillagePlacementService.examined() - examined);
                jobs += ContractOffers.generate(player, land, origin, COURIER).size();
                examined = VillagePlacementService.examined();
                for (int i = 0; i < again; i++) {
                    remembered[n * again + i] = open(player, land, origin);
                }
                helper.assertTrue(VillagePlacementService.examined() == examined, "opening the same board again examined places again");
            }
        } finally {
            structures(land.getServer(), before);
        }
        CourierCraftMod.LOGGER.info("RESULT jobs of a new board, waiting for each answer, {} boards at rank 5, {} jobs, at most {} places examined for one: in order, ms: {}; first {}; again {}",
                boards, jobs, most, millis(first), spread(first), spread(remembered));
        helper.assertTrue(jobs > 0, "no jobs, so nothing was measured");
        // Its rank's ring has 40 places, and each is looked at once.
        helper.assertTrue(most > 0 && most <= 40, "one opening examined " + most + " places");
        helper.assertTrue(remembered[remembered.length * 95 / 100] < 50_000_000, "opening a known board again takes longer than a tick: " + spread(remembered));
        helper.succeed();
    }

    /** Ten new boards at the highest rank: the server goes on while their jobs are found, and the menus then show the jobs a waiting search finds. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aNewBoardOpensWithoutHoldingUpTheServer")
    public static void aNewBoardOpensWithoutHoldingUpTheServer(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = reader(helper, 5);
        int boards = 10;
        long[] held = new long[boards], waited = new long[boards], since = new long[1];
        int[] ticks = new int[boards], jobs = new int[1];
        boolean before = structures(land.getServer(), true);
        var sequence = helper.startSequence();
        for (int n = 0; n < boards; n++) {
            int board = n;
            var origin = new ContractOffers.Origin(new UUID(180 + n, 0), new BlockPos(n * 8000, 80, 90_000), "test");
            sequence.thenExecute(() -> {
                forget(land);
                BoardOpenings.takeLongestPass();
                since[0] = System.nanoTime();
                ticks[board] = land.getServer().getTickCount();
                BoardOpenings.open(player, land, origin, COURIER, anyone -> true);
                helper.assertTrue(BoardOpenings.isWaiting(player) && player.containerMenu == player.inventoryMenu, "a new board has nothing to find out");
            }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still looking")).thenExecute(() -> {
                waited[board] = System.nanoTime() - since[0];
                ticks[board] = land.getServer().getTickCount() - ticks[board];
                held[board] = BoardOpenings.takeLongestPass();
                helper.assertTrue(player.containerMenu instanceof ContractsMenu, "no menu opened");
                var shown = ((ContractsMenu) player.containerMenu).rows();
                long examined = VillagePlacementService.examined();
                var expected = ContractsMenu.rows(ContractOffers.generate(player, land, origin, COURIER));
                helper.assertTrue(shown.equals(expected), "the menu shows " + shown + " instead of " + expected);
                helper.assertTrue(VillagePlacementService.examined() == examined, "the menu opened before everything was known");
                jobs[0] += shown.size();
                player.closeContainer();
            });
        }
        sequence.thenExecute(() -> {
            structures(land.getServer(), before);
            CourierCraftMod.LOGGER.info("RESULT opening a new board, {} boards at rank 5, {} jobs: longest the server was held at a time, in order, ms: {}; {}; until the menu {}; server ticks meanwhile {}",
                    boards, jobs[0], millis(held), spread(held), spread(waited), Arrays.toString(ticks));
            helper.assertTrue(jobs[0] > 0, "no jobs, so nothing was measured");
            // The very first may still load classes; none may cost the server a tick.
            helper.assertTrue(held[boards - 1] < 50_000_000, "opening a new board holds the server for longer than a tick: " + spread(held));
        }).thenSucceed();
    }

    /** While jobs are looked up, a second click asks nothing twice, another board takes over, and whoever leaves gets no menu; the wait has an end. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "anOpeningEndsWithThePlayerWhoWaitsForIt")
    public static void anOpeningEndsWithThePlayerWhoWaitsForIt(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = reader(helper, 5);
        List<ContractOffers.Origin> boards = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            boards.add(new ContractOffers.Origin(new UUID(280 + n, 0), new BlockPos(n * 8000, 80, 120_000), "test"));
        }
        boolean[] there = {true};
        boolean before = structures(land.getServer(), true);
        helper.startSequence().thenExecute(() -> {
            BoardOpenings.open(player, land, boards.get(0), COURIER, anyone -> there[0]);
            helper.assertTrue(BoardOpenings.isWaiting(player), "a new board has nothing to find out");
            long examined = VillagePlacementService.examined();
            BoardOpenings.open(player, land, boards.get(0), COURIER, anyone -> there[0]);
            helper.assertTrue(VillagePlacementService.examined() == examined, "a second click asked again");
            there[0] = false;
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still waiting for somebody who left")).thenExecute(() -> {
            helper.assertTrue(player.containerMenu == player.inventoryMenu, "a menu opened for somebody who left");
            there[0] = true;
            BoardOpenings.open(player, land, boards.get(1), COURIER, anyone -> true);
            BoardOpenings.open(player, land, boards.get(2), COURIER, anyone -> true);
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still looking")).thenExecute(() -> {
            helper.assertTrue(player.containerMenu instanceof ContractsMenu menu
                    && menu.rows().equals(ContractsMenu.rows(ContractOffers.generate(player, land, boards.get(2), COURIER))), "not the jobs of the board clicked last");
            player.closeContainer();
            BoardOpenings.open(player, land, boards.get(3), COURIER, anyone -> true);
            helper.assertTrue(BoardOpenings.isWaiting(player), "a new board has nothing to find out");
            // A job taken meanwhile ends the wait as well.
            BoardOpenings.open(player, land, boards.get(4), COURIER, anyone -> true);
            var spot = new ContractInstance.Target("minecraft:overworld", 0, 0, 0, UUID.randomUUID(), 0, 0);
            helper.assertTrue(ContractStorage.of(land.getServer()).journal().accept(ContractInstance.materialize(UUID.randomUUID(), player.getUUID(),
                    ContractData.current().contracts().get("dynamiccontracts:local_courier"), Map.of("source", spot, "recipient", spot), now(land), 1)), "accept");
            BoardOpenings.tick(System.nanoTime());
            helper.assertTrue(!BoardOpenings.isWaiting(player) && player.containerMenu == player.inventoryMenu, "still waiting with a job in hand");
            structures(land.getServer(), before);
        }).thenSucceed();
    }

    /**
     * One player clicks through a hundred new boards while the search is busy, then leaves. Only the last board may still
     * have places waiting, nothing may wait once the player is gone or the server forgets, and none of it may be worked on later.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "boardsClickedThroughLeaveNoSearchBehind")
    public static void boardsClickedThroughLeaveNoSearchBehind(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = reader(helper, 5);
        ThreadPoolExecutor worker = VillagePlacementService.worker();
        CountDownLatch busy = new CountDownLatch(1);
        boolean[] before = new boolean[1];
        long[] since = new long[1], done = new long[1];
        int[] waiting = new int[3];
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(idle(worker), "other searches are still going on")).thenExecute(() -> {
            before[0] = structures(land.getServer(), true);
            worker.execute(() -> await(busy));
            for (int n = 0; n < 100; n++) {
                BoardOpenings.open(player, land, new ContractOffers.Origin(new UUID(380 + n, 0), new BlockPos(n * 8000, 80, 180_000), "test"), COURIER, anyone -> true);
            }
            since[0] = System.nanoTime();
        }).thenWaitUntil(() -> helper.assertTrue(System.nanoTime() - since[0] > 2_000_000_000L, "the places may still be coming in")).thenExecute(() -> {
            waiting[0] = worker.getQueue().size();
            BoardOpenings.onPlayerLoggedOut(new PlayerEvent.PlayerLoggedOutEvent(player));
            waiting[1] = worker.getQueue().size();
            VillagePlacementService.forget();
            waiting[2] = worker.getQueue().size();
            done[0] = worker.getCompletedTaskCount();
            busy.countDown();
        }).thenWaitUntil(() -> helper.assertTrue(idle(worker), "still searching")).thenExecute(() -> {
            structures(land.getServer(), before[0]);
            long later = worker.getCompletedTaskCount() - done[0] - 1;
            CourierCraftMod.LOGGER.info("RESULT a hundred new boards clicked by one player: {} places waiting, {} after the player left, {} after forgetting, {} worked on afterwards",
                    waiting[0], waiting[1], waiting[2], later);
            helper.assertTrue(waiting[0] <= 4, waiting[0] + " places wait for one player's last board");
            helper.assertTrue(waiting[1] == 0, waiting[1] + " places wait for a player who left");
            helper.assertTrue(waiting[2] == 0 && later == 0, waiting[2] + " forgotten places still wait, " + later + " were worked on");
        }).thenSucceed();
    }

    /** The search by itself: it takes so many places and no more, one place only once, gives a place back when nobody waits, and ends when it is told to. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "theVillageSearchHasALimitAndAnEnd")
    public static void theVillageSearchHasALimitAndAnEnd(GameTestHelper helper) {
        VillageSearch search = new VillageSearch(8);
        AtomicInteger looks = new AtomicInteger();
        CountDownLatch held = new CountDownLatch(1), started = new CountDownLatch(1);
        // The generator keeps the first look waiting, so its place stays where it is.
        VillageSearch.Look look = question -> {
            looks.incrementAndGet();
            started.countDown();
            await(held);
            return Ground.LAND;
        };
        List<VillageSearch.Question> taken = new ArrayList<>();
        for (int n = 0; n < 256; n++) {
            var question = search.ask("first", place(n), () -> look);
            if (question != null) {
                taken.add(question);
            }
        }
        helper.assertTrue(taken.size() == 8 && search.size() == 8, taken.size() + " of 256 places were taken, not 8");
        helper.assertTrue(search.ask("second", place(5), () -> look) == taken.get(5) && search.size() == 8, "a place that is asked about already was taken again");
        helper.assertTrue(search.ask("second", place(100), () -> look) == null && search.known(place(100)) == null, "a refused place got an answer");
        search.leave("first", taken.get(5));
        helper.assertTrue(search.size() == 8 && !taken.get(5).over().isDone(), "a place was dropped though somebody still waits for it");
        search.leave("second", taken.get(5));
        helper.assertTrue(search.size() == 7 && taken.get(5).over().isDone() && search.known(place(5)) == null, "a place nobody waits for is still there");
        helper.assertTrue(search.ask("second", place(100), () -> look) != null && search.size() == 8, "the free place wasn't given to the next");
        await(started);
        long start = System.nanoTime();
        helper.assertFalse(search.close(200, TimeUnit.MILLISECONDS), "the look that is going on was not waited for");
        long took = System.nanoTime() - start;
        helper.assertTrue(search.worker().getQueue().isEmpty() && search.size() == 0 && taken.stream().allMatch(question -> question.over().isDone()), "places wait in a search that ended");
        helper.assertTrue(search.ask("second", place(7), () -> look) == null, "a search that ended took a place");
        held.countDown();
        helper.assertTrue(search.close(5, TimeUnit.SECONDS) && looks.get() == 1 && search.known(place(0)) == null, looks + " places were looked at, or an answer after the end counted");

        // A place two ask about is looked at for as long as one of them waits. Without them it is over at once, its answer doesn't count, and the place can be asked about anew.
        VillageSearch shared = new VillageSearch(8);
        CountDownLatch waits = new CountDownLatch(1), goesOn = new CountDownLatch(1);
        VillageSearch.Look silent = question -> {
            waits.countDown();
            await(goesOn);
            return Ground.OCEAN;
        };
        var left = shared.ask("first", place(0), () -> silent);
        helper.assertTrue(shared.ask("second", place(0), () -> silent) == left, "a place that is looked at was taken again");
        var next = shared.ask("third", place(1), () -> question -> Ground.LAND);
        await(waits);
        shared.leave("first", left);
        helper.assertTrue(left.isWanted() && !left.over().isDone() && !next.over().isDone(), "a look was stopped though somebody still waits for it");
        shared.leave("second", left);
        helper.assertTrue(!left.isWanted() && left.over().isDone(), "a look goes on though nobody waits for it");
        var again = shared.ask("second", place(0), () -> question -> Ground.LAND);
        helper.assertTrue(again != null && again != left, "a place that was given up can't be asked about again");
        goesOn.countDown();
        start = System.nanoTime();
        try {
            CompletableFuture.allOf(next.over(), again.over()).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("the next place had to wait for one that nobody needs", e);
        }
        long turn = System.nanoTime() - start;
        helper.assertTrue(shared.known(place(0)) == Ground.LAND && shared.known(place(1)) == Ground.LAND && shared.size() == 0, "the answer of a look that was given up counted");
        helper.assertTrue(shared.close(5, TimeUnit.SECONDS), "a search with nothing to do didn't end");
        CourierCraftMod.LOGGER.info("RESULT a look that both readers left: over at once, the next places done {} ms after the generator went on", turn / 1_000_000);

        // Work that can't be cut short: ending waits for it, but not for ever, and its answer doesn't count.
        VillageSearch slow = new VillageSearch(8);
        CountDownLatch begun = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger later = new AtomicInteger();
        slow.ask("first", place(0), () -> question -> {
            begun.countDown();
            await(release);
            return Ground.LAND;
        });
        for (int n = 1; n < 8; n++) {
            slow.ask("first", place(n), () -> question -> {
                later.incrementAndGet();
                return Ground.LAND;
            });
        }
        await(begun);
        helper.assertFalse(slow.close(200, TimeUnit.MILLISECONDS), "the busy place was not waited for");
        release.countDown();
        helper.assertTrue(slow.close(5, TimeUnit.SECONDS) && later.get() == 0 && slow.known(place(0)) == null, later + " places were looked at after the end");
        CourierCraftMod.LOGGER.info("RESULT a search for 8 places: took {} of 256, gave a look that hangs {} ms at its end", taken.size(), took / 1_000_000);
        helper.succeed();
    }

    /** The time is up while the search gets nowhere: the board shows the jobs that are certain, says that it isn't all, and never shows an empty list instead. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aBoardThatCouldNotFinishSaysSo")
    public static void aBoardThatCouldNotFinishSaysSo(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = reader(helper, 5);
        ThreadPoolExecutor worker = VillagePlacementService.worker();
        CountDownLatch busy = new CountDownLatch(1);
        boolean[] before = new boolean[1];
        ContractOffers.Origin[] board = new ContractOffers.Origin[1];
        PredictedVillage[] near = new PredictedVillage[1];
        List<Object> expected = new ArrayList<>();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(idle(worker), "other searches are still going on")).thenExecute(() -> {
            before[0] = structures(land.getServer(), true);
            for (int n = 0; n < 20 && board[0] == null; n++) {
                var origin = new ContractOffers.Origin(new UUID(580 + n, 0), new BlockPos(n * 8000, 80, 240_000), "test");
                var offers = ContractOffers.generate(player, land, origin, COURIER);
                near[0] = VillagePlacementService.sitesInRing(land, origin.home(), 5).getFirst();
                if (offers.size() == 2 && VillagePlacementService.ground(land, near[0]) == Ground.LAND) {
                    board[0] = origin;
                    expected.addAll(ContractsMenu.rows(offers));
                }
            }
            helper.assertTrue(board[0] != null, "no board with both jobs whose first place is land");
            worker.execute(() -> await(busy));

            forget(land);
            told(player);
            BoardOpenings.open(player, land, board[0], COURIER, anyone -> true);
            BoardOpenings.tick(System.nanoTime() + BoardOpenings.LIMIT);
            helper.assertTrue(!BoardOpenings.isWaiting(player) && player.containerMenu == player.inventoryMenu, "a board that knows nothing opened a list");
            helper.assertTrue(told(player), "nobody told the player why no list opened");
            helper.assertTrue(VillagePlacementService.searching() == 0, "the search goes on for a board that gave up");

            // The neighbor job needs the first place, the regional one another as well.
            VillagePlacementService.ground(land, near[0]);
            BoardOpenings.open(player, land, board[0], COURIER, anyone -> true);
            BoardOpenings.tick(System.nanoTime() + BoardOpenings.LIMIT);
            helper.assertTrue(player.containerMenu instanceof ContractsMenu menu && !menu.rows().isEmpty() && menu.rows().size() < expected.size() && expected.containsAll(menu.rows()),
                    "not the jobs that are certain");
            helper.assertTrue(told(player), "nobody told the player that jobs may be missing");
            player.closeContainer();

            busy.countDown();
            BoardOpenings.open(player, land, board[0], COURIER, anyone -> true);
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still looking")).thenExecute(() -> {
            helper.assertTrue(player.containerMenu instanceof ContractsMenu menu && menu.rows().equals(ContractsMenu.rows(ContractOffers.generate(player, land, board[0], COURIER)))
                    && menu.rows().size() == expected.size(), "the next click doesn't show all jobs");
            helper.assertFalse(told(player), "a complete list was called incomplete");
            structures(land.getServer(), before[0]);
            player.closeContainer();
        }).thenSucceed();
    }

    /**
     * The generator fails on the first place of a board, once. No other place takes its turn, nothing tries again by itself, and
     * nothing of it is kept: the same board opened again looks at the same place again and sends there.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aFailedLookIsTriedAgainAtTheNextOpening")
    public static void aFailedLookIsTriedAgainAtTheNextOpening(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer player = reader(helper, 5);
        ThreadPoolExecutor worker = VillagePlacementService.worker();
        ContractOffers.Origin[] board = new ContractOffers.Origin[1];
        ChunkPos[] first = new ChunkPos[1];
        PredictedVillage[] second = new PredictedVillage[1];
        AtomicInteger failures = new AtomicInteger();
        int[] since = new int[1];
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(idle(worker), "other searches are still going on")).thenExecute(() -> {
            for (int n = 0; n < 20 && board[0] == null; n++) {
                var origin = new ContractOffers.Origin(new UUID(880 + n, 0), new BlockPos(n * 8000, 80, 330_000), "test");
                List<PredictedVillage> ring = VillagePlacementService.sitesInRing(land, origin.home(), 5);
                if (VillagePlacementService.ground(land, ring.get(0)) == Ground.LAND && VillagePlacementService.ground(land, ring.get(1)) == Ground.LAND) {
                    board[0] = origin;
                    first[0] = chunks(ring).get(0);
                    second[0] = ring.get(1);
                }
            }
            helper.assertTrue(board[0] != null, "no board whose first two places are land");
            forget(land);
            // The second place is known to be land, so nothing but the rule keeps the job from going there.
            helper.assertTrue(VillagePlacementService.ground(land, second[0]) == Ground.LAND, "the second place isn't land any more");
            told(player);
            // Only the look at that one place fails; it takes the generator's biomes with it when it is asked for.
            failing(land, first[0], failures, () -> BoardOpenings.open(player, land, board[0], COURIER, anyone -> true));
            helper.assertTrue(BoardOpenings.isWaiting(player), "a new board has nothing to find out");
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still looking")).thenExecute(() -> since[0] = land.getServer().getTickCount())
        .thenWaitUntil(() -> helper.assertTrue(land.getServer().getTickCount() - since[0] >= 100, "it may still be tried again")).thenExecute(() -> {
            helper.assertTrue(failures.get() == 1 && VillagePlacementService.searching() == 0, "one opening looked " + failures + " times at a place that fails");
            helper.assertTrue(player.containerMenu == player.inventoryMenu, "another place took the turn of the one that failed");
            helper.assertTrue(told(player), "nobody told the player that jobs are missing");
            helper.assertTrue(VillagePlacementService.atOnce(land, first[0]) == null && VillageSites.of(land).at(first[0]) == null, "a look that failed was kept as an answer");

            long examined = VillagePlacementService.examined();
            BoardOpenings.open(player, land, board[0], COURIER, anyone -> true);
            helper.assertTrue(BoardOpenings.isWaiting(player) && VillagePlacementService.examined() == examined + 1, "the next opening didn't look at the place again");
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still looking")).thenExecute(() -> {
            helper.assertTrue(VillageSites.of(land).at(first[0]) == Ground.LAND, "the first place is " + VillageSites.of(land).at(first[0]));
            helper.assertTrue(player.containerMenu instanceof ContractsMenu menu && menu.rows().size() == 2
                    && menu.rows().equals(ContractsMenu.rows(ContractOffers.generate(player, land, board[0], COURIER))), "not all jobs at the next opening");
            helper.assertTrue(chunk(destinations(player, land, board[0]).get(NEIGHBOR).getFirst()).equals(first[0]), "the job doesn't lead to the first place");
            helper.assertFalse(told(player), "a complete list was called incomplete");
            player.closeContainer();

            // The same for somebody who waits for each answer.
            forget(land);
            failing(land, first[0], failures, () -> helper.assertTrue(ContractOffers.generate(player, land, board[0], COURIER).isEmpty(), "another place took the turn of the one that failed"));
            helper.assertTrue(chunk(destinations(player, land, board[0]).get(NEIGHBOR).getFirst()).equals(first[0]), "a look that failed was kept as an answer");
            CourierCraftMod.LOGGER.info("RESULT a look that fails once at a board's first place: no other place instead, one try in an opening, and the next opening sends there");
        }).thenSucceed();
    }

    /** More players at more new boards than the search takes at once: the rest waits its turn, no board takes more than its share, and all see the right jobs in the end. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "manyPlayersAtNewBoardsWaitTheirTurn")
    public static void manyPlayersAtNewBoardsWaitTheirTurn(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        int players = 40;
        ThreadPoolExecutor worker = VillagePlacementService.worker();
        CountDownLatch busy = new CountDownLatch(1);
        List<ServerPlayer> readers = new ArrayList<>();
        List<ContractOffers.Origin> boards = new ArrayList<>();
        // A board's pay and circuits change with the day, and unpaced days are short: a list is compared on the tick it is found open.
        List<List<?>> shown = new ArrayList<>(), right = new ArrayList<>();
        long[] day = new long[players];
        for (int n = 0; n < players; n++) {
            readers.add(reader(helper, 5));
            boards.add(new ContractOffers.Origin(new UUID(480 + n, 0), new BlockPos(n * 8000, 80, 210_000), "test"));
            shown.add(null);
            right.add(null);
        }
        ServerPlayer guest = reader(helper, 5);
        boolean[] before = new boolean[1];
        int[] most = new int[1], again = new int[1], full = new int[1];
        long[] since = new long[1], took = new long[players];
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(idle(worker), "other searches are still going on")).thenExecute(() -> {
            before[0] = structures(land.getServer(), true);
            BoardOpenings.takeLongestPass();
            worker.execute(() -> await(busy));
            // One board whose readers all need other places, more than its share.
            for (int n = 0; n < 4; n++) {
                BoardOpenings.open(readers.get(n), land, new ContractOffers.Origin(new UUID(479, 0), new BlockPos(n * 8000, 80, 215_000), "test"), COURIER, anyone -> true);
            }
            helper.assertTrue(VillagePlacementService.searching() == BoardOpenings.BOARD_LIMIT, "one board has " + VillagePlacementService.searching() + " places in the search");
            for (int n = 0; n < 4; n++) {
                BoardOpenings.onPlayerLoggedOut(new PlayerEvent.PlayerLoggedOutEvent(readers.get(n)));
            }
            helper.assertTrue(VillagePlacementService.searching() == 0, "places wait for readers who left");

            BoardOpenings.open(readers.get(0), land, boards.get(0), COURIER, anyone -> true);
            int one = VillagePlacementService.searching();
            BoardOpenings.open(guest, land, boards.get(0), COURIER, anyone -> true);
            helper.assertTrue(one > 0 && one <= BoardOpenings.BOARD_LIMIT && VillagePlacementService.searching() == one, "one board has " + one + " places in the search, " + VillagePlacementService.searching() + " with a second player");
            BoardOpenings.onPlayerLoggedOut(new PlayerEvent.PlayerLoggedOutEvent(guest));
            helper.assertTrue(VillagePlacementService.searching() == one, "a guest who left took the board's places along");
            for (int n = 1; n < players; n++) {
                BoardOpenings.open(readers.get(n), land, boards.get(n), COURIER, anyone -> true);
            }
            full[0] = VillagePlacementService.searching();
            BoardOpenings.tick(System.nanoTime());
            helper.assertTrue(full[0] == VillagePlacementService.CAPACITY && VillagePlacementService.searching() == full[0], full[0] + " places are in the search");
            helper.assertTrue(readers.stream().allMatch(player -> BoardOpenings.isWaiting(player) && player.containerMenu == player.inventoryMenu), "a board that has to wait its turn opened");
            since[0] = System.nanoTime();
            busy.countDown();
        }).thenWaitUntil(() -> {
            most[0] = Math.max(most[0], VillagePlacementService.searching());
            for (int n = 0; n < players; n++) {
                ServerPlayer player = readers.get(n);
                if (shown.get(n) != null || BoardOpenings.isWaiting(player)) {
                    continue;
                }
                // On a day's first ticks nobody can say from which day the list is.
                boolean incomplete = told(player) || now(land) % 24_000 < 3;
                if (!incomplete) {
                    day[n] = now(land) / 24_000;
                    right.set(n, ContractsMenu.rows(ContractOffers.generate(player, land, boards.get(n), COURIER)));
                    shown.set(n, player.containerMenu instanceof ContractsMenu menu ? menu.rows() : List.of("no list and no word why"));
                    took[n] = System.nanoTime() - since[0];
                }
                player.closeContainer();
                if (incomplete) {
                    again[0]++;
                    BoardOpenings.open(player, land, boards.get(n), COURIER, anyone -> true);
                }
            }
            helper.assertTrue(shown.stream().noneMatch(rows -> rows == null), "somebody still waits");
        }).thenExecute(() -> {
            long held = BoardOpenings.takeLongestPass();
            int jobs = 0;
            for (int n = 0; n < players; n++) {
                helper.assertTrue(shown.get(n).equals(right.get(n)), "board " + n + " shows " + shown.get(n) + " instead of " + right.get(n));
                jobs += right.get(n).size();
            }
            structures(land.getServer(), before[0]);
            CourierCraftMod.LOGGER.info("RESULT {} players at {} new boards at once: {} places in the search at the start, at most {} later; {} jobs, all lists right; until the list {}; {} clicked again; on game days {}; longest the server was held: {}",
                    players, players, full[0], most[0], jobs, spread(took), again[0], Arrays.toString(day), spread(new long[]{held}));
            helper.assertTrue(most[0] <= VillagePlacementService.CAPACITY, most[0] + " places were in the search");
            helper.assertTrue(jobs > 0, "no jobs, so nothing was measured");
        }).thenSucceed();
    }

    /** The server stops in the middle of a search and starts again: nothing of the old search is left or goes on, new boards open right, and an accepted job is as it was. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aStoppedServerLeavesNoSearchBehind")
    public static void aStoppedServerLeavesNoSearchBehind(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        MinecraftServer server = land.getServer();
        ServerPlayer player = reader(helper, 5), carrier = courier(helper, 5);
        ThreadPoolExecutor worker = VillagePlacementService.worker();
        CountDownLatch busy = new CountDownLatch(1);
        var origin = new ContractOffers.Origin(new UUID(680, 0), new BlockPos(0, 80, 270_000), "test");
        boolean[] before = new boolean[1];
        long[] done = new long[1], took = new long[1];
        ContractInstance[] job = new ContractInstance[1];
        int[] waiting = new int[1];
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(idle(worker), "other searches are still going on")).thenExecute(() -> {
            before[0] = structures(server, true);
            for (int n = 0; n < 20 && job[0] == null; n++) {
                job[0] = ContractOffers.generate(carrier, land, new ContractOffers.Origin(new UUID(700 + n, 0), new BlockPos(8000 + n * 8000, 80, 270_000), "test"), COURIER).stream()
                        .map(ContractOffers.Offer::plan).filter(plan -> plan.definition().equals(NEIGHBOR)).findFirst().orElse(null);
            }
            helper.assertTrue(job[0] != null && ContractStorage.of(server).journal().accept(job[0]), "no job to another village to accept");
            worker.execute(() -> await(busy));
            BoardOpenings.open(player, land, origin, COURIER, anyone -> true);
            waiting[0] = worker.getQueue().size();
            helper.assertTrue(waiting[0] > 0, "nothing waits, so nothing can be left behind");
            done[0] = worker.getCompletedTaskCount();

            long start = System.nanoTime();
            BoardOpenings.onServerStopping(new ServerStoppingEvent(server));
            VillagePlacementService.onServerStopping(new ServerStoppingEvent(server));
            took[0] = System.nanoTime() - start;
            helper.assertTrue(took[0] < 8_000_000_000L, "work that doesn't end holds the stop up for " + took[0] / 1_000_000 + " ms");
            helper.assertTrue(!BoardOpenings.isWaiting(player) && worker.getQueue().isEmpty() && VillagePlacementService.searching() == 0, "places wait in a stopped server");
            // Whatever still comes in is refused, and a refusal looks like neither an answer nor an empty board.
            told(player);
            BoardOpenings.open(player, land, origin, COURIER, anyone -> true);
            helper.assertTrue(VillagePlacementService.searching() == 0 && worker.getQueue().isEmpty(), "a stopped server took a place");
            BoardOpenings.tick(System.nanoTime() + BoardOpenings.LIMIT);
            helper.assertTrue(player.containerMenu == player.inventoryMenu && told(player), "a refused search looks like a board without jobs");
            BoardOpenings.onServerStopped(new ServerStoppedEvent(server));
            VillagePlacementService.onServerStopped(new ServerStoppedEvent(server));
            busy.countDown();
        }).thenWaitUntil(() -> helper.assertTrue(worker.isTerminated(), "the old search still runs")).thenExecute(() -> {
            long later = worker.getCompletedTaskCount() - done[0] - 1;
            helper.assertTrue(later == 0, later + " places were worked on after the stop");
            VillagePlacementService.onServerAboutToStart(new ServerAboutToStartEvent(server));
            helper.assertTrue(VillagePlacementService.worker() != worker && VillagePlacementService.examined() == 0, "the new server goes on with the old search");
            BoardOpenings.open(player, land, origin, COURIER, anyone -> true);
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(player), "still looking")).thenExecute(() -> {
            helper.assertTrue(player.containerMenu instanceof ContractsMenu menu && menu.rows().equals(ContractsMenu.rows(ContractOffers.generate(player, land, origin, COURIER))), "not the board's jobs after the restart");
            player.closeContainer();
            var kept = reopen(land, ContractStorage.of(server)).journal().active(carrier.getUUID());
            helper.assertTrue(ContractStorage.of(server).journal().active(carrier.getUUID()).equals(Optional.of(job[0])) && kept.equals(Optional.of(job[0])), "the accepted job changed: " + kept);
            structures(server, before[0]);
            CourierCraftMod.LOGGER.info("RESULT a server that stops in the middle of a search: {} places waited, 0 worked on later; work that doesn't end held the stop up for {} ms; accepted job unchanged", waiting[0], took[0] / 1_000_000);
            ContractStorage.of(server).journal().expire(job[0]);
        }).thenSucceed();
    }

    /** A generator that keeps a look waiting is waited for as long as anybody needs the place, and not a moment longer; the next board gets its turn when that look comes back. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aHeldLookIsLeftWithTheLastReader")
    public static void aHeldLookIsLeftWithTheLastReader(GameTestHelper helper) {
        ServerLevel land = naturalLand(helper);
        ServerPlayer first = reader(helper, 5), second = reader(helper, 5), next = reader(helper, 5);
        VillageSearch search = VillagePlacementService.search();
        ThreadPoolExecutor worker = search.worker();
        var stuck = new ContractOffers.Origin(new UUID(780, 0), new BlockPos(0, 80, 300_000), "test");
        var other = new ContractOffers.Origin(new UUID(781, 0), new BlockPos(8000, 80, 300_000), "test");
        VillageSearch.Question[] silent = new VillageSearch.Question[1];
        CountDownLatch begun = new CountDownLatch(1), goesOn = new CountDownLatch(1);
        boolean[] before = new boolean[1], over = new boolean[3];
        long[] since = new long[1], silentPlace = new long[1];
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(idle(worker), "other searches are still going on")).thenExecute(() -> {
            before[0] = structures(land.getServer(), true);
            // The first place the board needs, and a look at it that hangs. Its readers share this look.
            List<ChunkPos> needed = new ArrayList<>();
            ContractOffers.generate(first, land, stuck, COURIER, place -> {
                needed.add(new ChunkPos(place.targetBlockPos()));
                return Ground.LAND;
            });
            silent[0] = search.ask("nobody", new VillageSearch.Place(land, needed.getFirst()), () -> question -> {
                begun.countDown();
                await(goesOn);
                return Ground.OCEAN;
            });
            silentPlace[0] = needed.getFirst().getWorldPosition().asLong();
            await(begun);
            BoardOpenings.open(first, land, stuck, COURIER, anyone -> true);
            BoardOpenings.open(second, land, stuck, COURIER, anyone -> true);
            search.leave("nobody", silent[0]);
            over[0] = silent[0].over().isDone();
            BoardOpenings.onPlayerLoggedOut(new PlayerEvent.PlayerLoggedOutEvent(first));
            over[1] = silent[0].over().isDone() || !silent[0].isWanted();
            BoardOpenings.onPlayerLoggedOut(new PlayerEvent.PlayerLoggedOutEvent(second));
            over[2] = silent[0].over().isDone();
            told(next);
            since[0] = System.nanoTime();
            BoardOpenings.open(next, land, other, COURIER, anyone -> true);
            goesOn.countDown();
        }).thenWaitUntil(() -> helper.assertFalse(BoardOpenings.isWaiting(next), "still looking")).thenExecute(() -> {
            long took = System.nanoTime() - since[0];
            boolean incomplete = told(next);
            CourierCraftMod.LOGGER.info("RESULT a look that hangs: given up with two readers left {}, with one left {}, with none left {}; the next board opened after {} ms, {}",
                    over[0], over[1], over[2], took / 1_000_000, incomplete ? "incomplete" : "complete");
            helper.assertFalse(over[0] || over[1], "a place was given up though somebody still waits for it");
            helper.assertTrue(over[2], "the search goes on waiting for a place that nobody needs any more");
            helper.assertTrue(!incomplete && next.containerMenu instanceof ContractsMenu menu && menu.rows().equals(ContractsMenu.rows(ContractOffers.generate(next, land, other, COURIER))),
                    "the next board had to wait for a place that nobody needs any more");
            helper.assertTrue(VillageSites.of(land).at(new ChunkPos(BlockPos.of(silentPlace[0]))) == null, "the answer of a look that was given up was kept");
            next.closeContainer();
            structures(land.getServer(), before[0]);
        }).thenSucceed();
    }

    private static VillageSearch.Place place(int n) {
        return new VillageSearch.Place(Level.OVERWORLD, new ChunkPos(n, 0).toLong());
    }

    /** Whether the player was told since the last time that a board isn't complete. */
    private static boolean told(ServerPlayer player) {
        boolean told = false;
        EmbeddedChannel channel = (EmbeddedChannel) player.connection.getConnection().channel();
        for (Object sent = channel.readOutbound(); sent != null; sent = channel.readOutbound()) {
            told |= sent instanceof ClientboundSystemChatPacket chat && chat.content().getContents() instanceof TranslatableContents text
                    && text.getKey().equals("message.dynamicvehicles.dispatcher.not_all_known");
        }
        return told;
    }

    private static boolean idle(ThreadPoolExecutor worker) {
        return worker.getQueue().isEmpty() && worker.getActiveCount() == 0;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A courier whose connection takes the menu; the mock player's own never agreed on the mod loader's channels. */
    private static ServerPlayer reader(GameTestHelper helper, int rank) {
        ServerPlayer player = courier(helper, rank);
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("neoforge", "advanced_open_screen"));
        return player;
    }

    private static List<String> millis(long[] nanos) {
        return Arrays.stream(nanos).mapToObj(n -> String.format(Locale.ROOT, "%.1f", n / 1e6)).toList();
    }

    private static long open(ServerPlayer player, ServerLevel level, ContractOffers.Origin origin) {
        long start = System.nanoTime();
        ContractOffers.generate(player, level, origin, COURIER);
        return System.nanoTime() - start;
    }

    /** Sorts the times and says their median, 95th percentile and maximum in milliseconds. */
    private static String spread(long[] nanos) {
        Arrays.sort(nanos);
        return String.format(Locale.ROOT, "median %.3f ms, p95 %.3f ms, max %.3f ms (%d)",
                nanos[nanos.length / 2] / 1e6, nanos[nanos.length * 95 / 100] / 1e6, nanos[nanos.length - 1] / 1e6, nanos.length);
    }

    /** The saved form is written out here on purpose: a change of the save format must fail this test. */
    private static String saved(ServerPlayer player, UUID issuer, BlockPos home, BlockPos to, long accepted) {
        String source = "{\"dimension\":\"minecraft:overworld\",\"x\":%d,\"y\":%d,\"z\":%d,\"participant\":\"%s\",\"regionX\":0,\"regionZ\":0,\"profession\":\"\"}"
                .formatted(home.getX(), home.getY(), home.getZ(), issuer);
        String target = "{\"dimension\":\"minecraft:overworld\",\"x\":%d,\"y\":%d,\"z\":%d,\"regionX\":7,\"regionZ\":-3,\"profession\":\"\"}"
                .formatted(to.getX(), to.getY(), to.getZ());
        String step = "{\"step\":{\"action\":\"%s\",\"target\":\"%s\",\"item\":\"\",\"count\":%d,\"entity\":\"\",\"radius\":%d,\"description\":\"%s\"},\"target\":%s}";
        return ("{\"id\":\"%s\",\"player\":\"%s\",\"definition\":\"dynamiccontracts:neighbor_courier\",\"title\":\"Neighbor delivery\","
                + "\"acceptedTick\":%d,\"deadlineTick\":%d,\"reward\":21,\"difficulty\":0.3,\"steps\":[%s,%s,%s,%s],\"cursor\":0,\"spawned\":[],\"defeated\":[],"
                + "\"scoring\":{\"base\":100,\"per100Blocks\":20,\"perItem\":2,\"perKill\":30,\"perCheckpoint\":20,\"perRank\":25,\"perSecondRemaining\":2},"
                + "\"acceptedRank\":2,\"plannedDistance\":512.5}").formatted(UUID.randomUUID(), player.getUUID(), accepted, accepted + 96000,
                step.formatted("TAKE_PARCEL", "source", 0, 6, "Collect sealed parcel", source),
                step.formatted("REACH", "recipient", 0, 48, "Travel to the village location", target),
                step.formatted("GIVE_PARCEL", "recipient", 0, 64, "Deliver parcel to a local villager", target),
                step.formatted("REWARD", "source", 0, 6, "Collect reward", source));
    }

    static ServerLevel naturalLand(GameTestHelper helper) {
        ServerLevel land = helper.getLevel().getServer().getLevel(ResourceKey.create(Registries.DIMENSION,
                ResourceLocation.fromNamespaceAndPath(CourierCraftMod.MODID, "natural_land")));
        helper.assertTrue(land != null, "the test world lacks its natural dimension");
        return land;
    }

    private static BlockPos board(int n) {
        return new BlockPos((n % 8) * 4000, 80, (n / 8) * 4000);
    }

    static ChunkPos chunk(ContractInstance.Target target) {
        return new ChunkPos(SectionPos.blockToSectionCoord(target.x()), SectionPos.blockToSectionCoord(target.z()));
    }

    /** The valid village start that world generation leaves in this chunk, if any. The game makes the chunk; the test only reads it. */
    static Optional<StructureStart> startedVillage(ServerLevel land, ChunkPos chunk) {
        var structures = land.registryAccess().registryOrThrow(Registries.STRUCTURE);
        return land.getChunk(chunk.x, chunk.z, ChunkStatus.STRUCTURE_STARTS, true).getAllStarts().entrySet().stream()
                .filter(e -> e.getValue().isValid() && structures.wrapAsHolder(e.getKey()).is(StructureTags.VILLAGE))
                .map(Map.Entry::getValue).findFirst();
    }

    /** Has the game generate the land a village stands on, houses and people included, and keeps those chunks loaded. */
    private static List<ChunkPos> build(ServerLevel land, StructureStart village) {
        BoundingBox box = village.getBoundingBox();
        List<ChunkPos> chunks = new ArrayList<>(ChunkPos.rangeClosed(
                new ChunkPos(SectionPos.blockToSectionCoord(box.minX()), SectionPos.blockToSectionCoord(box.minZ())),
                new ChunkPos(SectionPos.blockToSectionCoord(box.maxX()), SectionPos.blockToSectionCoord(box.maxZ()))).toList());
        for (ChunkPos c : chunks) {
            land.setChunkForced(c.x, c.z, true);
            land.getChunk(c.x, c.z);
        }
        return chunks;
    }

    /** Switches the world setting the generator asks before it starts any structure; returns what it was. */
    static boolean structures(MinecraftServer server, boolean on) {
        WorldOptions options = server.getWorldData().worldGenOptions();
        boolean before = options.generateStructures();
        try {
            Field setting = WorldOptions.class.getDeclaredField("generateStructures");
            setting.setAccessible(true);
            setting.setBoolean(options, on);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (options.generateStructures() != on) {
            throw new IllegalStateException("the world setting did not change");
        }
        return before;
    }

    /** Far off and never the same twice, so that the land is new even in a world that was used before. */
    static BlockPos farOff(ServerLevel level) {
        return new BlockPos(100_000 + level.random.nextInt(900_000), 0, 100_000 + level.random.nextInt(900_000));
    }

    /** Where each job leads, apart from the board itself; by the job's name. */
    private static Map<String, List<ContractInstance.Target>> destinations(ServerPlayer player, ServerLevel level, ContractOffers.Origin origin) {
        Map<String, List<ContractInstance.Target>> places = new LinkedHashMap<>();
        for (var offer : ContractOffers.generate(player, level, origin, COURIER)) {
            places.put(offer.plan().definition(), offer.plan().steps().stream().map(ContractInstance.ResolvedStep::target)
                    .filter(target -> !origin.id().equals(target.participant())).toList());
        }
        return places;
    }

    static List<ChunkPos> chunks(List<PredictedVillage> places) {
        return places.stream().map(place -> new ChunkPos(place.targetBlockPos())).toList();
    }

    /** The order of a ring as steps from the region in its middle, so that rings around different homes can be compared. */
    private static List<RegionCoord> steps(List<PredictedVillage> ring) {
        List<RegionCoord> regions = ring.stream().map(place -> place.identity().region()).toList();
        int x = regions.stream().mapToInt(RegionCoord::x).sum() / regions.size(), z = regions.stream().mapToInt(RegionCoord::z).sum() / regions.size();
        return regions.stream().map(region -> new RegionCoord(region.x() - x, region.z() - z)).toList();
    }

    /** A villager that isn't in the world but has a workplace there. */
    private static Villager worker(GameTestHelper helper, ServerLevel land, BlockPos work) {
        Villager villager = EntityType.VILLAGER.create(land);
        helper.assertTrue(villager != null, "no villager");
        villager.moveTo(work.east(2).getCenter());
        villager.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(land.dimension(), work));
        helper.assertTrue(ContractOffers.home(villager, land).equals(work), "not at home at its workplace");
        return villager;
    }

    private static Villager reload(ServerLevel land, Villager villager) {
        Villager again = EntityType.VILLAGER.create(land);
        again.load(villager.saveWithoutId(new CompoundTag()));
        return again;
    }

    /** The places this villager's jobs lead to, by the job's name. */
    private static Map<String, List<ChunkPos>> route(ServerPlayer player, ServerLevel land, Villager villager) {
        Map<String, List<ChunkPos>> route = new LinkedHashMap<>();
        destinations(player, land, new ContractOffers.Origin(villager.getUUID(), villager.blockPosition(), "test", ContractOffers.home(villager, land)))
                .forEach((job, places) -> route.put(job, places.stream().map(NextVillageGameTests::chunk).distinct().toList()));
        return route;
    }

    /** Lets the generator fail at one place for as long as this runs. Whoever takes its biomes meanwhile keeps the ones that fail. */
    private static void failing(ServerLevel land, ChunkPos place, AtomicInteger failures, Runnable act) {
        ChunkGenerator generator = land.getChunkSource().getGenerator();
        BiomeSource real = generator.getBiomeSource();
        int badX = QuartPos.fromBlock(place.getMiddleBlockX()), badZ = QuartPos.fromBlock(place.getMiddleBlockZ());
        biomes(generator, new BiomeSource() {
            @Override
            protected MapCodec<? extends BiomeSource> codec() {
                throw new UnsupportedOperationException();
            }

            @Override
            protected Stream<Holder<Biome>> collectPossibleBiomes() {
                return real.possibleBiomes().stream();
            }

            @Override
            public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler climate) {
                if (x == badX && z == badZ) {
                    failures.incrementAndGet();
                    throw new IllegalStateException("a test lets this look fail");
                }
                return real.getNoiseBiome(x, y, z, climate);
            }
        });
        try {
            act.run();
        } finally {
            biomes(generator, real);
        }
    }

    private static void biomes(ChunkGenerator generator, BiomeSource biomes) {
        try {
            Field field = ChunkGenerator.class.getDeclaredField("biomeSource");
            field.setAccessible(true);
            field.set(generator, biomes);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (generator.getBiomeSource() != biomes) {
            throw new IllegalStateException("the generator's biomes did not change");
        }
    }

    /** Forgets every look at this land, the saved ones too. */
    private static void forget(ServerLevel level) {
        VillagePlacementService.forget();
        VillageSites.of(level).forget();
    }

    /** A player of the given rank with empty pockets. */
    static ServerPlayer courier(GameTestHelper helper, int rank) {
        ServerPlayer player = GameTestMockPlayers.create(helper);
        player.moveTo(helper.absolutePos(new BlockPos(2, 2, 2)).getCenter());
        ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection()).add(ResourceLocation.fromNamespaceAndPath("dynamicvehicles", "delivery_hud"));
        var storage = ContractStorage.of(player.server);
        var definition = ContractData.current().contracts().get("dynamiccontracts:local_courier");
        var spot = new ContractInstance.Target("minecraft:overworld", 0, 0, 0, UUID.randomUUID(), 0, 0);
        for (int n = 0; n < (rank - 1) * 3; n++) {
            var job = ContractInstance.materialize(UUID.randomUUID(), player.getUUID(), definition, Map.of("source", spot, "recipient", spot), now(helper.getLevel()), 1);
            helper.assertTrue(storage.journal().accept(job), "practice job refused");
            while (!job.complete()) {
                var next = job.advance();
                helper.assertTrue(storage.journal().replace(job, next, now(helper.getLevel()), "test-mock-player"), "practice job stuck");
                job = next;
            }
        }
        helper.assertTrue(storage.journal().rank(player.getUUID()) == rank, "wrong rank");
        return player;
    }

    /** The mock player acts in the other dimension for one moment; it has no client that could follow a real change of worlds. */
    static void in(ServerLevel land, ServerPlayer player, BlockPos at, Runnable act) {
        ServerLevel back = player.serverLevel();
        var from = player.position();
        player.setServerLevel(land);
        player.moveTo(at.getCenter());
        try {
            act.run();
        } finally {
            player.setServerLevel(back);
            player.moveTo(from);
        }
    }

    static ContractStorage reopen(ServerLevel level, ContractStorage storage) {
        return ContractStorage.load(storage.save(new CompoundTag(), level.registryAccess()), level.registryAccess());
    }

    static long now(ServerLevel level) {
        return level.getServer().overworld().getGameTime();
    }

    static int emeralds(ServerPlayer player) {
        return player.getInventory().items.stream().filter(s -> s.is(Items.EMERALD)).mapToInt(ItemStack::getCount).sum();
    }
}
