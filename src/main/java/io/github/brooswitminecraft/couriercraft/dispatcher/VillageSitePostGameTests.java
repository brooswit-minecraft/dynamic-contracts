package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import io.github.brooswitminecraft.couriercraft.contracts.ContractOffers;
import io.github.brooswitminecraft.couriercraft.contracts.ContractService;
import io.github.brooswitminecraft.couriercraft.contracts.ContractStorage;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The board, bell and villager that a village site without a village gets when its land is first made. In the dimension
 * of ordinary terrain that {@link NextVillageGameTests} describes, on land the game's own generator makes.
 */
@GameTestHolder(CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class VillageSitePostGameTests {
    private VillageSitePostGameTests() {}

    /** A post as it is found in the land. */
    private record Post(BlockPos board, UUID villager) {}

    /**
     * Many sites, made at the same time: one post at each that is neither ocean nor a village, and nothing at those or
     * at an ordinary chunk. Then all of it is unloaded and read back: every post is still the only one there, and where
     * there was none, as in land explored without this mod, none appears.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "everyEmptySiteOnNewLandGetsOnePost")
    public static void everyEmptySiteOnNewLandGetsOnePost(GameTestHelper helper) {
        ServerLevel land = NextVillageGameTests.naturalLand(helper);
        boolean before = NextVillageGameTests.structures(land.getServer(), true);
        List<ChunkPos> empty = new ArrayList<>(), villages = new ArrayList<>(), oceans = new ArrayList<>(), ordinary = new ArrayList<>();
        BlockPos middle = new BlockPos(200_000, 80, 200_000);
        for (int ring = 1; ring <= 5 && (empty.size() < 10 || villages.size() < 3 || oceans.size() < 3); ring++) {
            for (ChunkPos site : NextVillageGameTests.chunks(VillagePlacementService.sitesInRing(land, middle, ring))) {
                boolean village = NextVillageGameTests.startedVillage(land, site).isPresent();
                boolean ocean = land.getChunk(site.x, site.z, ChunkStatus.BIOMES, true).getNoiseBiome(QuartPos.fromBlock(site.getMiddleBlockX()),
                        QuartPos.fromBlock(land.getMaxBuildHeight() - 1), QuartPos.fromBlock(site.getMiddleBlockZ())).is(BiomeTags.IS_OCEAN);
                List<ChunkPos> kind = village ? villages : ocean ? oceans : empty;
                if (kind.size() < (kind == empty ? 10 : 3)) {
                    kind.add(site);
                }
            }
        }
        helper.assertTrue(empty.size() == 10 && villages.size() == 3 && oceans.size() == 3, "too few sites of a kind: " + empty + villages + oceans);
        for (int n = 0; n < 3; n++) {
            ordinary.add(new ChunkPos(empty.get(n).x + 6, empty.get(n).z));
        }
        List<ChunkPos> all = new ArrayList<>(empty);
        all.addAll(villages);
        all.addAll(oceans);
        all.addAll(ordinary);

        Map<ChunkPos, Post> posts = new HashMap<>();
        Set<ChunkPos> unloaded = new HashSet<>();
        Consumer<ChunkEvent.Unload> unloading = event -> {
            if (event.getLevel() == land) {
                unloaded.add(event.getChunk().getPos());
            }
        };
        ChunkPos[] cleared = new ChunkPos[1];
        all.forEach(chunk -> keep(land, chunk, true));
        helper.startSequence().thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(all.stream().allMatch(chunk -> isThere(land, chunk)), "the land is still being made");
        }).thenExecute(() -> {
            NextVillageGameTests.structures(land.getServer(), before);
            for (ChunkPos site : empty) {
                List<BlockPos> boards = boards(land, site);
                List<Villager> villagers = villagers(land, site);
                helper.assertTrue(boards.size() == 1 && villagers.size() == 1, boards + " and " + villagers + " at " + site + ", which has no village");
                BlockPos board = boards.getFirst();
                helper.assertTrue(new ChunkPos(board).equals(site), "the board at " + board + " is not in the site's own chunk " + site);
                helper.assertTrue(land.getBlockState(board.above()).is(Blocks.BELL) && land.getBlockState(board.above()).canSurvive(land, board.above()), "no bell on the board at " + board);
                helper.assertTrue(land.getBlockState(board.below()).isSolid() && land.getFluidState(board.below()).isEmpty(), "the board at " + board + " doesn't stand on dry ground");
                helper.assertTrue(land.canSeeSky(board.above(2)) || land.getBrightness(net.minecraft.world.level.LightLayer.SKY, board.above(2)) > 0, "the board at " + board + " is under ground");
                helper.assertTrue(villagers.getFirst().isAlive() && !villagers.getFirst().isBaby() && villagers.getFirst().distanceToSqr(board.getCenter()) < 48 * 48, "the villager is not near its board");
                helper.assertTrue(SettlementFounder.existingPostOrVillage(land, new BlockPos(board.getX(), land.getMinBuildHeight(), board.getZ())), "a supply expedition doesn't recognize the post");
                posts.put(site, new Post(board, villagers.getFirst().getUUID()));
            }
            for (ChunkPos other : all.subList(empty.size(), all.size())) {
                helper.assertTrue(boards(land, other).isEmpty(), "a post at " + other + ", which is " + (villages.contains(other) ? "a village" : oceans.contains(other) ? "ocean" : "no site"));
            }
            // One of them as it would be in land explored before the mod came: a site with nothing on it.
            cleared[0] = empty.getFirst();
            Post gone = posts.remove(cleared[0]);
            land.removeBlock(gone.board().above(), false);
            land.removeBlock(gone.board(), false);
            villagers(land, cleared[0]).forEach(Villager::discard);
            NeoForge.EVENT_BUS.addListener(ChunkEvent.Unload.class, unloading);
            all.forEach(chunk -> keep(land, chunk, false));
        }).thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(unloaded.containsAll(all) && all.stream().noneMatch(chunk -> land.areEntitiesLoaded(chunk.toLong())), "the land is still loaded");
        }).thenExecute(() -> {
            NeoForge.EVENT_BUS.unregister(unloading);
            all.forEach(chunk -> keep(land, chunk, true));
        }).thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(all.stream().allMatch(chunk -> isThere(land, chunk)), "the land is still being read");
        }).thenExecute(() -> {
            posts.forEach((site, post) -> {
                helper.assertTrue(boards(land, site).equals(List.of(post.board())) && land.getBlockState(post.board().above()).is(Blocks.BELL),
                        "the post at " + site + " changed: " + boards(land, site));
                helper.assertTrue(villagers(land, site).stream().map(Villager::getUUID).toList().equals(List.of(post.villager())), "not the one villager of before at " + site);
            });
            helper.assertTrue(all.stream().filter(chunk -> !posts.containsKey(chunk)).allMatch(chunk -> boards(land, chunk).isEmpty()), "a post appeared in land that existed already");
            helper.assertFalse(VillageSitePost.VILLAGE_SITE_POST.get().place(new FeaturePlaceContext<>(Optional.empty(), land, land.getChunkSource().getGenerator(),
                    land.random, cleared[0].getWorldPosition(), NoneFeatureConfiguration.INSTANCE)), "the step of land making works on land that exists");
            helper.assertTrue(boards(land, cleared[0]).isEmpty() && villagers(land, cleared[0]).isEmpty(), "somebody or something appeared in land that existed already");
            CourierCraftMod.LOGGER.info("RESULT posts: all 10 empty sites made at the same time have one board, bell and villager, in their own chunk; none at 3 villages, 3 oceans and 3 ordinary chunks; the same after unloading and reading back, and none came to a site in existing land");
            all.forEach(chunk -> keep(land, chunk, false));
        }).thenSucceed();
    }

    /** A job to a site without a village: opening the board makes no land there, the villager takes the work at the post by itself, and the parcel is delivered and paid once. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aJobToAnEmptySiteIsDeliveredToTheVillagerThere")
    public static void aJobToAnEmptySiteIsDeliveredToTheVillagerThere(GameTestHelper helper) {
        ServerLevel land = NextVillageGameTests.naturalLand(helper);
        ServerPlayer player = NextVillageGameTests.courier(helper, 2);
        boolean before = NextVillageGameTests.structures(land.getServer(), true);
        ContractOffers.Offer offer = null;
        ContractOffers.Origin origin = null;
        ChunkPos to = null;
        for (int board = 0; board < 20 && to == null; board++) {
            origin = new ContractOffers.Origin(new UUID(board, 7), new BlockPos(-200_000 + board * 4000, 80, 200_000), "test");
            offer = ContractOffers.generate(player, land, origin, NextVillageGameTests.COURIER).stream()
                    .filter(o -> o.plan().definition().equals(NextVillageGameTests.NEIGHBOR)).findFirst().orElse(null);
            if (offer == null) {
                continue;
            }
            ChunkPos at = NextVillageGameTests.chunk(offer.plan().steps().get(1).target());
            helper.assertFalse(land.hasChunk(at.x, at.z), "offering a job made the land it leads to");
            helper.assertTrue(boards(land, at).isEmpty(), "offering a job built a post");
            if (NextVillageGameTests.startedVillage(land, at).isEmpty()) {
                to = at;
            }
        }
        helper.assertTrue(to != null, "no job to an empty site among 20 boards");
        ChunkPos site = to;
        ContractOffers.Offer job = offer;
        ContractOffers.Origin issuer = origin;
        keep(land, site, true);
        BlockPos[] built = new BlockPos[1];
        helper.assertTrue(ContractService.accept(player, job), "accept");
        var storage = ContractStorage.of(land.getServer());
        UUID id = storage.journal().active(player.getUUID()).orElseThrow().id();
        int completed = storage.journal().completed(player.getUUID()).size();
        NextVillageGameTests.in(land, player, issuer.pos(), () -> helper.assertTrue(ContractService.interact(player, issuer.id(), issuer.pos()), "pickup"));
        helper.startSequence().thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(isThere(land, site), "the land is still being made");
        }).thenExecute(() -> {
            helper.assertTrue(boards(land, site).size() == 1 && villagers(land, site).size() == 1, boards(land, site) + " and " + villagers(land, site) + " at " + site);
            built[0] = boards(land, site).getFirst();
        }).thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(worksAt(land, site, built[0]), "the villager has not taken the work at the board yet");
        }).thenWaitUntil(() -> {
            land.resetEmptyTime();
            NextVillageGameTests.in(land, player, built[0], () -> ContractService.tick(player, NextVillageGameTests.now(land)));
            var active = storage.journal().active(player.getUUID()).orElseThrow();
            helper.assertTrue(active.cursor() == 2 && active.current().target().participant() != null, "the villager doesn't take the parcel yet");
        }).thenExecute(() -> {
            NextVillageGameTests.structures(land.getServer(), before);
            var active = storage.journal().active(player.getUUID()).orElseThrow();
            helper.assertTrue(NextVillageGameTests.reopen(land, storage).journal().active(player.getUUID()).equals(Optional.of(active)), "the job changed in a save");
            Villager villager = villagers(land, site).getFirst();
            helper.assertTrue(villager.getUUID().equals(active.current().target().participant()), "somebody else is to take the parcel");
            ContractService.rewards(player, storage);
            int purse = NextVillageGameTests.emeralds(player);
            NextVillageGameTests.in(land, player, villager.blockPosition(), () -> {
                helper.assertTrue(ContractService.interact(player, villager.getUUID(), villager.blockPosition()), "delivery");
                ContractService.tick(player, NextVillageGameTests.now(land));
            });
            ContractService.rewards(player, storage);
            ContractService.rewards(player, storage);
            helper.assertTrue(storage.journal().active(player.getUUID()).isEmpty() && storage.journal().completed(player.getUUID()).size() == completed + 1, "not completed exactly once");
            var score = storage.journal().scoreFor(id).orElseThrow();
            int paid = NextVillageGameTests.emeralds(player) - purse;
            helper.assertTrue(score.score() == active.scoring().score(active, score.completedTick()) && paid == active.reward(), "score " + score.score() + ", paid " + paid + " instead of " + active.reward());
            helper.assertTrue(boards(land, site).equals(List.of(built[0])) && villagers(land, site).size() == 1, "the delivery changed the post");
            CourierCraftMod.LOGGER.info("RESULT delivery to the post at an empty site: {} blocks, score {}, {} emeralds", active.plannedDistance(), score.score(), paid);
            keep(land, site, false);
        }).thenSucceed();
    }

    /**
     * A site in the middle of a lake whose neighbors were made before it, each of them with dry ground, as when somebody
     * walked along the shore earlier. The post stays in the site's own chunk, on a small footing at the water's surface,
     * and nothing is written into the older land. Later the villager takes the work there as anywhere else.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aSiteInALakeBesideOlderLandKeepsToItsOwnChunk")
    public static void aSiteInALakeBesideOlderLandKeepsToItsOwnChunk(GameTestHelper helper) {
        ServerLevel land = lakeLand(helper);
        // The lake has a biome that villages can start in, so that it has sites; none starts here.
        boolean structures = NextVillageGameTests.structures(land.getServer(), false);
        List<ChunkPos> sites = NextVillageGameTests.chunks(VillagePlacementService.sitesInRing(land, NextVillageGameTests.farOff(land), 1));
        helper.assertTrue(sites.size() == 8, "the lake has no village sites: " + sites);
        ChunkPos site = sites.get(0), alone = sites.get(1);
        List<ChunkPos> around = ChunkPos.rangeClosed(site, 1).filter(chunk -> !chunk.equals(site)).toList();
        int water = land.getMinBuildHeight() + LAKE - 1;
        for (ChunkPos chunk : around) {
            ChunkAccess older = land.getChunk(chunk.x, chunk.z, ChunkStatus.FEATURES, true);
            surface(chunk, water, water).forEach(pos -> older.setBlockState(pos, Blocks.STONE_BRICKS.defaultBlockState(), false));
        }
        ChunkAccess before = land.getChunk(site.x, site.z, ChunkStatus.STRUCTURE_STARTS, true);
        helper.assertFalse(before.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES), "the site was made before its neighbors");
        Map<BlockPos, BlockState> older = blocks(land, around, water);
        ChunkAccess made = land.getChunk(site.x, site.z, ChunkStatus.FEATURES, true);
        helper.assertTrue(blocks(land, around, water).equals(older), "the land made earlier was changed");
        helper.assertTrue(around.stream().allMatch(chunk -> ((ProtoChunk) land.getChunk(chunk.x, chunk.z, ChunkStatus.FEATURES, true)).getEntities().isEmpty()), "somebody was put into the land made earlier");
        Map<Block, Long> found = surface(site, water, water + 4).map(pos -> made.getBlockState(pos).getBlock()).collect(Collectors.groupingBy(block -> block, Collectors.counting()));
        helper.assertTrue(found.equals(Map.of(Blocks.WATER, 256L - 9, Blocks.OAK_PLANKS, 9L, DispatcherBlocks.DISPATCH_BOARD.get(), 1L, Blocks.BELL, 1L, Blocks.AIR, 4 * 256L - 2)), "in the lake: " + found);
        helper.assertTrue(((ProtoChunk) made).getEntities().stream().map(entity -> entity.getString("id")).toList().equals(List.of("minecraft:villager")), "not exactly one villager");
        BlockPos[] built = new BlockPos[1];
        keep(land, site, true);
        keep(land, alone, true);
        helper.startSequence().thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(isThere(land, site) && isThere(land, alone), "the land is still being made");
        }).thenExecute(() -> {
            NextVillageGameTests.structures(land.getServer(), structures);
            for (ChunkPos chunk : List.of(site, alone)) {
                List<BlockPos> boards = boards(land, chunk);
                helper.assertTrue(boards.size() == 1 && new ChunkPos(boards.getFirst()).equals(chunk) && boards.getFirst().getY() == water + 1
                        && land.getBlockState(boards.getFirst().above()).is(Blocks.BELL) && villagers(land, chunk).size() == 1, boards + " and " + villagers(land, chunk) + " at " + chunk);
            }
            built[0] = boards(land, site).getFirst();
        }).thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(worksAt(land, site, built[0]), "the villager on the lake has not taken the work at the board yet");
        }).thenExecute(() -> {
            helper.assertTrue(boards(land, site).equals(List.of(built[0])) && villagers(land, site).size() == 1, "not one post any more");
            CourierCraftMod.LOGGER.info("RESULT lake: one post on nine planks in the site's own chunk; {} blocks of the eight chunks made earlier unchanged; the villager works at the board; a second lake site with new land around it got one post too", older.size());
            keep(land, site, false);
            keep(land, alone, false);
        }).thenSucceed();
    }

    /** Whichever block is refused, and also when the villager is: the land is as it was and nobody is there. Then, with nothing refused, the post stands. */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aPostThatCannotBeFinishedLeavesNothing")
    public static void aPostThatCannotBeFinishedLeavesNothing(GameTestHelper helper) {
        ServerLevel land = lakeLand(helper);
        ChunkPos site = NextVillageGameTests.chunks(VillagePlacementService.sitesInRing(land, NextVillageGameTests.farOff(land), 1)).getFirst();
        ChunkPos chunk = new ChunkPos(site.x + 6, site.z);
        int water = land.getMinBuildHeight() + LAKE - 1;
        keep(land, chunk, true);
        helper.startSequence().thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(isThere(land, chunk), "the land is still being made");
        }).thenExecute(() -> {
            VillageSitePost.Plan plan = VillageSitePost.plan(land, chunk, List.of());
            helper.assertTrue(plan != null && plan.blocks().size() == 11, "not nine planks, board and bell: " + plan);
            Map<BlockPos, BlockState> before = blocks(land, List.of(chunk), water);
            for (int refused = 1; refused <= plan.blocks().size() + 1; refused++) {
                Villager villager = villager(land, plan);
                boolean refuseVillager = refused > plan.blocks().size();
                helper.assertFalse(VillageSitePost.put(refusing(land, refuseVillager ? 0 : refused, refuseVillager), plan, villager), "reported as done though step " + refused + " was refused");
                helper.assertTrue(blocks(land, List.of(chunk), water).equals(before), "a part was left when step " + refused + " was refused");
                helper.assertTrue(land.getEntity(villager.getUUID()) == null, "a villager was left when step " + refused + " was refused");
            }
            Villager villager = villager(land, plan);
            helper.assertTrue(VillageSitePost.put(refusing(land, 0, false), plan, villager), "refused though nothing was");
            helper.assertTrue(plan.blocks().entrySet().stream().allMatch(block -> land.getBlockState(block.getKey()) == block.getValue()) && land.getEntity(villager.getUUID()) == villager, "the post is not complete");
            villager.discard();
            CourierCraftMod.LOGGER.info("RESULT unfinished posts: with each of the {} blocks and then the villager refused, the land was as before and nobody there", plan.blocks().size());
            keep(land, chunk, false);
        }).thenSucceed();
    }

    /**
     * Another mod may hand the steps of land making the game's level in a wrapper of its own, to guard what they write;
     * Nether Depths does that for every chunk. The post comes there too, written through that wrapper and not past it.
     * The land is then loaded as if that step had been cut off before it was saved: the game repeats it, still one post.
     */
    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", timeoutTicks = 1_000_000,
            batch = "aWrappedLevelGetsThePostToo")
    public static void aWrappedLevelGetsThePostToo(GameTestHelper helper) {
        ServerLevel land = NextVillageGameTests.naturalLand(helper);
        boolean before = NextVillageGameTests.structures(land.getServer(), true);
        ChunkPos empty = null, village = null;
        BlockPos middle = new BlockPos(-400_000, 80, -400_000);
        for (int ring = 1; ring <= 5 && (empty == null || village == null); ring++) {
            for (ChunkPos site : NextVillageGameTests.chunks(VillagePlacementService.sitesInRing(land, middle, ring))) {
                if (NextVillageGameTests.startedVillage(land, site).isPresent()) {
                    village = site;
                } else if (VillagePlacementService.ground(land, land.getChunk(site.x, site.z, ChunkStatus.BIOMES, true)) != VillagePlacementService.Ground.OCEAN) {
                    empty = site;
                }
            }
        }
        helper.assertTrue(empty != null && village != null, "no empty site or no village: " + empty + ", " + village);
        List<BlockPos> written = new ArrayList<>();
        List<Villager> added = new ArrayList<>();
        ProtoChunk none = decorateWrapped(land, village, written, added);
        helper.assertTrue(written.isEmpty() && none.getBlockEntitiesPos().stream().noneMatch(pos -> none.getBlockState(pos).is(DispatcherBlocks.DISPATCH_BOARD.get())),
                "a post in the village at " + village);
        added.clear();
        ChunkPos site = empty;
        ProtoChunk made = decorateWrapped(land, site, written, added);
        List<BlockPos> boards = made.getBlockEntitiesPos().stream().filter(pos -> made.getBlockState(pos).is(DispatcherBlocks.DISPATCH_BOARD.get())).toList();
        helper.assertTrue(boards.size() == 1 && boards.equals(written), "boards " + boards + ", written through the wrapper " + written);
        helper.assertTrue(made.getBlockState(boards.getFirst().above()).is(Blocks.BELL) && added.size() == 1, "bell or villager missing: " + added);
        BlockPos board = boards.getFirst();
        UUID villager = added.getFirst().getUUID();
        keep(land, site, true);
        helper.startSequence().thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(isThere(land, site), "the land is still being made");
        }).thenExecute(() -> {
            NextVillageGameTests.structures(land.getServer(), before);
            helper.assertTrue(boards(land, site).equals(List.of(board)) && villagers(land, site).stream().map(Villager::getUUID).toList().equals(List.of(villager)),
                    "not the one post any more: " + boards(land, site) + ", " + villagers(land, site));
        }).thenWaitUntil(() -> {
            land.resetEmptyTime();
            helper.assertTrue(worksAt(land, site, board), "the villager has not taken the work at the board yet");
        }).thenExecute(() -> {
            CourierCraftMod.LOGGER.info("RESULT wrapped level: one board, bell and villager at an empty site, all written through the wrapper; none at a village; still one after the step was repeated, and the villager works there");
            keep(land, site, false);
        }).thenSucceed();
    }

    /** Bedrock, stone and water in the lake dimension of the test world, up to and with the water's surface. */
    private static final int LAKE = 16;

    private static ServerLevel lakeLand(GameTestHelper helper) {
        ServerLevel land = helper.getLevel().getServer().getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(CourierCraftMod.MODID, "lake_land")));
        helper.assertTrue(land != null, "the test world lacks its lake dimension");
        return land;
    }

    private static Stream<BlockPos> surface(ChunkPos chunk, int from, int to) {
        return BlockPos.betweenClosedStream(chunk.getMinBlockX(), from, chunk.getMinBlockZ(), chunk.getMaxBlockX(), to, chunk.getMaxBlockZ()).map(BlockPos::immutable);
    }

    /** What stands at the surface of these chunks. */
    private static Map<BlockPos, BlockState> blocks(ServerLevel land, List<ChunkPos> chunks, int water) {
        Map<BlockPos, BlockState> blocks = new HashMap<>();
        for (ChunkPos chunk : chunks) {
            ChunkAccess made = land.getChunk(chunk.x, chunk.z, ChunkStatus.FEATURES, true);
            surface(chunk, water, water + 4).forEach(pos -> blocks.put(pos, made.getBlockState(pos)));
        }
        return blocks;
    }

    private static Villager villager(ServerLevel land, VillageSitePost.Plan plan) {
        Villager villager = new Villager(EntityType.VILLAGER, land);
        villager.moveTo(plan.villager().getBottomCenter());
        return villager;
    }

    /** The same land, but it refuses the block set at the given turn, counted from one (none at zero), or the villager. */
    private static WorldGenLevel refusing(ServerLevel land, int turn, boolean villager) {
        int[] turns = new int[1];
        return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] {WorldGenLevel.class}, (proxy, method, args) -> {
            if (method.getName().equals("setBlock") && ++turns[0] == turn || method.getName().equals("addFreshEntity") && villager) {
                return false;
            }
            return method.invoke(land, args);
        });
    }

    /**
     * The step of land making that adds everything on the ground, as the game runs it for this chunk, but with its level
     * in a wrapper. Notes the boards and villagers that go through the wrapper.
     */
    private static ProtoChunk decorateWrapped(ServerLevel land, ChunkPos site, List<BlockPos> boards, List<Villager> villagers) {
        ChunkPos.rangeClosed(site, 1).forEach(chunk -> land.getChunk(chunk.x, chunk.z, ChunkStatus.CARVERS, true));
        ProtoChunk own = (ProtoChunk) land.getChunk(site.x, site.z, ChunkStatus.CARVERS, true);
        ChunkMap chunks = land.getChunkSource().chunkMap;
        List<GenerationChunkHolder> held = new ArrayList<>();
        try {
            StaticCache2D<GenerationChunkHolder> around = StaticCache2D.create(site.x, site.z, 8, (x, z) -> {
                GenerationChunkHolder holder = chunks.acquireGeneration(ChunkPos.asLong(x, z));
                held.add(holder);
                return holder;
            });
            WorldGenRegion region = new WorldGenRegion(land, around, ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES), own);
            WorldGenLevel wrapped = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] {WorldGenLevel.class}, (proxy, method, args) -> {
                if (method.getName().equals("setBlock") && ((BlockState) args[1]).is(DispatcherBlocks.DISPATCH_BOARD.get())) {
                    boards.add(((BlockPos) args[0]).immutable());
                } else if (method.getName().equals("addFreshEntity") && args[0] instanceof Villager villager) {
                    villagers.add(villager);
                }
                try {
                    return method.invoke(region, args);
                } catch (InvocationTargetException thrown) {
                    throw thrown.getCause();
                }
            });
            Heightmap.primeHeightmaps(own, EnumSet.of(Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.WORLD_SURFACE));
            land.getChunkSource().getGenerator().applyBiomeDecoration(wrapped, own, land.structureManager().forWorldGenRegion(region));
        } finally {
            held.forEach(chunks::releaseGeneration);
        }
        return own;
    }

    /** Whether the one villager here has the job at this board. */
    private static boolean worksAt(ServerLevel land, ChunkPos site, BlockPos board) {
        List<Villager> villagers = villagers(land, site);
        return villagers.size() == 1 && villagers.getFirst().getVillagerData().getProfession() == DispatcherProfession.DISPATCHER.get()
                && villagers.getFirst().getBrain().getMemory(MemoryModuleType.JOB_SITE).equals(Optional.of(GlobalPos.of(land.dimension(), board)));
    }

    /** Asks the game for this chunk and those around it, as a player there would, without waiting for them. Entities move in all nine. */
    private static void keep(ServerLevel land, ChunkPos chunk, boolean on) {
        if (on) {
            land.getChunkSource().addRegionTicket(TicketType.FORCED, chunk, 3, chunk);
        } else {
            land.getChunkSource().removeRegionTicket(TicketType.FORCED, chunk, 3, chunk);
        }
    }

    private static boolean isThere(ServerLevel land, ChunkPos chunk) {
        return ChunkPos.rangeClosed(chunk, 1).allMatch(c -> land.getChunkSource().getChunkNow(c.x, c.z) != null && land.areEntitiesLoaded(c.toLong()));
    }

    /** Every Dispatch Board in and next to this chunk, by the blocks and not only by the game's list of workplaces. */
    private static List<BlockPos> boards(ServerLevel land, ChunkPos chunk) {
        Set<BlockPos> boards = new LinkedHashSet<>();
        ChunkPos.rangeClosed(chunk, 1).forEach(c -> {
            LevelChunk made = land.getChunkSource().getChunkNow(c.x, c.z);
            if (made != null) {
                made.getBlockEntities().keySet().stream().filter(pos -> made.getBlockState(pos).is(DispatcherBlocks.DISPATCH_BOARD.get())).forEach(boards::add);
            }
        });
        Set<BlockPos> listed = new HashSet<>(land.getPoiManager().getInSquare(type -> type.value() == DispatcherPoiTypes.DISPATCH_BOARD.get(),
                new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ()), 24, PoiManager.Occupancy.ANY).map(PoiRecord::getPos).toList());
        if (!listed.equals(boards)) {
            throw new GameTestAssertException("boards " + boards + " at " + chunk + ", and workplaces " + listed);
        }
        return List.copyOf(boards);
    }

    private static List<Villager> villagers(ServerLevel land, ChunkPos chunk) {
        return List.copyOf(land.getEntities(EntityType.VILLAGER, new AABB(chunk.getMinBlockX() - 16, land.getMinBuildHeight(), chunk.getMinBlockZ() - 16,
                chunk.getMaxBlockX() + 17, land.getMaxBuildHeight(), chunk.getMaxBlockZ() + 17), villager -> true));
    }
}
