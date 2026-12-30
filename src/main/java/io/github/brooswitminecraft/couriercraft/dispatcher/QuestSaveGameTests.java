package io.github.brooswitminecraft.couriercraft.dispatcher;

import com.google.gson.JsonParser;
import io.github.brooswitminecraft.couriercraft.contracts.ContractData;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.ContractJournal;
import io.github.brooswitminecraft.couriercraft.contracts.ContractStorage;
import net.minecraft.SharedConstants;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Real save files, forward to quests, back to an older version and forward again.
 *
 * <p>The first file holds what v0.1.0-beta.4's own classes wrote (questtest/saves/beta4.json). The older version's turn
 * is played by {@link ContractStorage#load} alone, which reads and writes the main file as beta.4 does and knows of no other.
 */
@GameTestHolder(io.github.brooswitminecraft.couriercraft.CourierCraftMod.MODID)
@PrefixGameTestTemplate(false)
public final class QuestSaveGameTests {
    private QuestSaveGameTests() {}

    private static final UUID ANNA = UUID.fromString("00000000-0000-4000-8000-0000000000a1"), BEN = UUID.fromString("00000000-0000-4000-8000-0000000000a2");

    /** One world's data folder. */
    record World(Path folder, ServerLevel level) {
        static World create(ServerLevel level) {
            try {
                return new World(Files.createTempDirectory("contracts-world-"), level);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        Path file(String name) {
            return folder.resolve(name + ".dat");
        }
        void write(String name, CompoundTag tag) {
            var root = new CompoundTag();
            root.put("data", tag);
            root.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
            try {
                NbtIo.writeCompressed(root, file(name));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        CompoundTag read(String name) {
            try {
                return NbtIo.readCompressed(file(name), NbtAccounter.unlimitedHeap()).getCompound("data");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        byte[] bytes(Path file) {
            try {
                return Files.readAllBytes(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        List<Path> files() {
            try (var files = Files.list(folder)) {
                return files.toList();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        /** A server start of this version, through Minecraft's own storage. */
        ContractStorage open() {
            return ContractStorage.open(new DimensionDataStorage(folder.toFile(), DataFixers.getDataFixer(), level.registryAccess()), folder);
        }
        /** A save of the world: Minecraft writes what is marked as changed. */
        void save(ContractStorage storage) {
            save(ContractStorage.NAME, storage);
            save(ContractStorage.QUESTS, storage.quests());
        }
        private void save(String name, SavedData data) {
            if (!data.isDirty()) return;
            write(name, data.save(new CompoundTag(), level.registryAccess()));
            data.setDirty(false);
        }
        void delete() {
            try {
                for (Path file : files()) Files.delete(file);
                Files.delete(folder);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** What a restart makes of this record. */
    static ContractStorage reopen(ServerLevel level, ContractStorage storage) {
        World world = World.create(level);
        world.write(ContractStorage.NAME, storage.save(new CompoundTag(), level.registryAccess()));
        world.write(ContractStorage.QUESTS, storage.quests().save(new CompoundTag(), level.registryAccess()));
        var reopened = world.open();
        world.delete();
        return reopened;
    }

    private static CompoundTag beta4(ServerLevel level) {
        try (var in = level.getServer().getResourceManager().openAsReader(ResourceLocation.parse("questtest:saves/beta4.json"))) {
            var json = JsonParser.parseReader(in).getAsJsonObject();
            var tag = new CompoundTag();
            tag.putInt("Schema", json.get("Schema").getAsInt());
            for (String name : List.of("Scores", "Active", "Completed")) {
                var list = new ListTag();
                json.getAsJsonArray(name).forEach(row -> list.add(StringTag.valueOf(row.getAsString())));
                tag.put(name, list);
            }
            return tag;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The rows of a save, whatever their order and that of the defeated monsters in them. */
    private static Set<Object> rows(CompoundTag tag) {
        Set<Object> rows = new HashSet<>();
        for (String name : List.of("Scores", "Active", "Completed")) for (Tag row : tag.getList(name, Tag.TAG_STRING)) {
            var json = JsonParser.parseString(row.getAsString()).getAsJsonObject();
            var defeated = json.remove("defeated");
            rows.add(List.of(name, json, defeated == null ? Set.of() : new HashSet<>(defeated.getAsJsonArray().asList())));
        }
        return rows;
    }

    private static ContractInstance job(String name, UUID player, Map<String, Integer> places) {
        Map<String, ContractInstance.Target> targets = new java.util.HashMap<>();
        places.forEach((place, east) -> targets.put(place, new ContractInstance.Target("minecraft:overworld", east, 64, 0, UUID.randomUUID(), 0, 0)));
        return ContractInstance.materialize(UUID.randomUUID(), player, ContractData.current().contracts().get(name), targets, 20000, 1,
                targets.getOrDefault("issuer", targets.get("source")));
    }

    private static ContractInstance finish(ContractJournal journal, ContractInstance job) {
        while (!job.complete()) {
            var next = job.quest() == null ? job.advance() : job.finish(job.open().getLast(), 20100);
            if (!journal.replace(job, next, 20100, "Player")) throw new IllegalStateException("stuck at " + job);
            job = next;
        }
        return job;
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "anOlderVersionKeepsItsJobsAndScoresBesideQuests")
    public static void anOlderVersionKeepsItsJobsAndScoresBesideQuests(GameTestHelper helper) {
        World world = World.create(helper.getLevel());
        var registries = helper.getLevel().registryAccess();
        var before = beta4(helper.getLevel());
        world.write(ContractStorage.NAME, before);

        // Forward. Without a quest nothing changes, and no second file appears.
        var storage = world.open();
        helper.assertFalse(storage.isDirty(), "loading alone marks an old save as changed");
        storage.setDirty();
        world.save(storage);
        helper.assertTrue(world.read(ContractStorage.NAME).getInt("Schema") == 2 && rows(world.read(ContractStorage.NAME)).equals(rows(before)), "an old save changed without a quest");
        helper.assertTrue(world.files().size() == 1, "files without a quest: " + world.files());

        // Ben has a plain job and Anna none. Anna finishes one quest and starts another.
        helper.assertTrue(storage.journal().accept(job("questtest:toll", ANNA, Map.of("issuer", 0, "road", 40))), "quest refused");
        var paid = finish(storage.journal(), storage.journal().active(ANNA).orElseThrow());
        var quest = job("questtest:toll", ANNA, Map.of("issuer", 0, "road", 40));
        helper.assertTrue(storage.journal().accept(quest), "second quest refused");
        storage.setDirty();
        helper.assertTrue(storage.quests().isDirty(), "the quests wouldn't be written");
        world.save(storage);
        helper.assertTrue(world.read(ContractStorage.NAME).getInt("Schema") == 2 && rows(world.read(ContractStorage.NAME)).equals(rows(before)), "quests changed what an older version reads");
        helper.assertTrue(rows(world.read(ContractStorage.QUESTS)).size() == 3, "not two quests and a score in their own file");

        // Back. The older version has every job and score, finishes Ben's, gives Anna one and writes its file.
        byte[] quests = world.bytes(world.file(ContractStorage.QUESTS));
        var old = ContractStorage.load(world.read(ContractStorage.NAME), registries);
        helper.assertTrue(old.journal().allScores().size() == 4 && old.journal().allCompleted().size() == 4 && old.journal().allActive().size() == 2, "the older version lost something");
        var done = finish(old.journal(), old.journal().active(BEN).orElseThrow());
        var errand = job("dynamiccontracts:local_courier", ANNA, Map.of("source", 0, "recipient", 30));
        helper.assertTrue(old.journal().accept(errand), "no job in the older version");
        world.write(ContractStorage.NAME, old.save(new CompoundTag(), registries));

        // Forward again. Everything from both turns is there; Anna's quest waits for her errand.
        helper.assertTrue(Arrays.equals(quests, world.bytes(world.file(ContractStorage.QUESTS))), "the quests file was touched");
        storage = world.open();
        var journal = storage.journal();
        helper.assertTrue(journal.allScores().size() == 6 && journal.scoreFor(paid.id()).isPresent() && journal.scoreFor(done.id()).isPresent(), "scores lost on the way");
        helper.assertTrue(journal.completed(ANNA).size() == 4 && journal.completed(BEN).size() == 2, "finished jobs lost on the way");
        helper.assertTrue(journal.active(ANNA).orElseThrow().equals(errand) && journal.allActive().contains(quest) && journal.allActive().size() == 3, "the errand or the waiting quest is gone");
        storage.setDirty();
        world.save(storage);
        storage = world.open();
        finish(storage.journal(), storage.journal().active(ANNA).orElseThrow());
        helper.assertTrue(storage.journal().resume(ANNA).orElseThrow().equals(quest) && storage.journal().active(ANNA).orElseThrow().equals(quest), "the quest didn't go on");
        storage.setDirty();
        world.save(storage);
        storage = world.open();
        helper.assertTrue(storage.journal().active(ANNA).orElseThrow().equals(quest) && storage.journal().allScores().size() == 7, "the last save lost something");
        helper.assertTrue(world.files().size() == 2, "unexpected files: " + world.files());
        world.delete();
        helper.succeed();
    }

    @GameTest(templateNamespace = "dynamicvehicles", template = "dispatch_profession", batch = "aSaveNobodyCanReadIsKeptBeforeAnythingIsWritten")
    public static void aSaveNobodyCanReadIsKeptBeforeAnythingIsWritten(GameTestHelper helper) {
        for (String broken : List.of(ContractStorage.NAME, ContractStorage.QUESTS)) {
            World world = World.create(helper.getLevel());
            var first = world.open();
            finish(first.journal(), accepted(first, job("questtest:toll", ANNA, Map.of("issuer", 0, "road", 40))));
            finish(first.journal(), accepted(first, job("dynamiccontracts:local_courier", ANNA, Map.of("source", 0, "recipient", 30))));
            first.setDirty();
            world.save(first);
            var newer = world.read(broken);
            newer.putInt("Schema", 99);
            world.write(broken, newer);
            byte[] bytes = world.bytes(world.file(broken));

            Path kept = world.folder().resolve(broken + ".unread-1.dat");
            var storage = world.open();
            helper.assertTrue(storage.journal().allScores().size() == 1, "the file that can be read wasn't");
            helper.assertTrue(Arrays.equals(bytes, world.bytes(kept)), "no copy of " + broken);
            world.open();
            helper.assertTrue(world.files().size() == 3, "a copy of the same file at every start: " + world.files());
            finish(storage.journal(), accepted(storage, job("questtest:toll", BEN, Map.of("issuer", 0, "road", 40))));
            storage.setDirty();
            world.save(storage);
            helper.assertTrue(Arrays.equals(bytes, world.bytes(kept)) && !Arrays.equals(bytes, world.bytes(world.file(broken))), "the copy changed, or the game didn't go on");
            helper.assertTrue(world.open().journal().allScores().size() == 2, "what came after isn't saved");
            world.delete();
        }
        helper.succeed();
    }

    private static ContractInstance accepted(ContractStorage storage, ContractInstance job) {
        if (!storage.journal().accept(job)) throw new IllegalStateException("refused");
        return job;
    }
}
