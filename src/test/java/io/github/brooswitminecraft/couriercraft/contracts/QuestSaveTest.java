package io.github.brooswitminecraft.couriercraft.contracts;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Plain contracts and quests are one record in play and two on disk. The plain part is a save that v0.1.0-beta.4's own classes wrote. */
class QuestSaveTest {
    private static final UUID ANNA = UUID.fromString("00000000-0000-4000-8000-0000000000a1"), BEN = UUID.fromString("00000000-0000-4000-8000-0000000000a2");
    private static final ContractInstance.Target HOME = new ContractInstance.Target("minecraft:overworld", 0, 64, 0, UUID.randomUUID(), 0, 0);
    private static final ContractInstance.Target ROAD = new ContractInstance.Target("minecraft:overworld", 40, 64, 0, null, 0, 0);

    private static JsonObject beta4() throws Exception { return JsonParser.parseString(Files.readString(Path.of("src/gametest/resources/data/questtest/saves/beta4.json"))).getAsJsonObject(); }
    private static <T> List<T> rows(JsonObject save, String list, Class<T> type) {
        List<T> rows = new ArrayList<>();
        for (var row : save.getAsJsonArray(list)) rows.add(ContractCatalog.GSON.fromJson(row.getAsString(), type));
        return rows;
    }
    private static ContractJournal journal(JsonObject save) {
        var journal = new ContractJournal();
        journal.restore(rows(save, "Active", ContractInstance.class), rows(save, "Completed", ContractInstance.class), rows(save, "Scores", ContractJournal.ScoreEntry.class), false);
        return journal;
    }
    private static JsonObject save(ContractJournal journal) {
        var save = new JsonObject();
        save.add("Active", texts(journal.allActive()));
        save.add("Completed", texts(journal.allCompleted()));
        save.add("Scores", texts(journal.allScores()));
        return save;
    }
    private static JsonArray texts(List<?> rows) {
        var texts = new JsonArray();
        for (var row : rows) texts.add(ContractCatalog.GSON.toJson(row));
        return texts;
    }
    /** What the save says, whatever the order: neither the lists nor the defeated monsters have one. */
    private static List<String> said(JsonObject save) {
        List<String> said = new ArrayList<>();
        for (String list : List.of("Active", "Completed", "Scores")) for (var text : save.getAsJsonArray(list)) {
            var row = JsonParser.parseString(text.getAsString()).getAsJsonObject();
            if (row.has("defeated")) {
                var sorted = new JsonArray();
                row.getAsJsonArray("defeated").asList().stream().map(id -> id.getAsString()).sorted().forEach(sorted::add);
                row.add("defeated", sorted);
            }
            said.add(list + row);
        }
        return said.stream().sorted().toList();
    }
    private static ContractInstance toll(UUID player) throws Exception {
        var json = JsonParser.parseString(Files.readString(Path.of("src/gametest/resources/data/questtest/dynamic_contracts/contracts/toll.json")));
        return ContractInstance.materialize(UUID.randomUUID(), player, ContractCatalog.parseContract("questtest:toll", json), Map.of("issuer", HOME, "road", ROAD), 20000, 1, HOME);
    }
    private static ContractInstance finish(ContractInstance quest, String name) {
        return quest.finish(quest.quest().nodes().stream().map(Quest.Node::name).toList().indexOf(name), 20100);
    }
    private static ContractInstance complete(ContractJournal journal, ContractInstance quest) {
        assertTrue(journal.accept(quest));
        for (int n = 0; !quest.complete(); n++) {
            var next = finish(quest, List.of("buy_off", "home", "pay").get(n));
            assertTrue(journal.replace(quest, next, 20100, "Quester"));
            quest = next;
        }
        return quest;
    }

    @Test void whatAnOlderVersionWroteStaysAsItWroteItBesideQuests() throws Exception {
        var journal = journal(beta4());
        assertEquals(said(beta4()), said(save(journal.part(false))), "changed by loading alone");
        assertFalse(journal.hasQuests());
        assertEquals(List.of(), said(save(journal.part(true))));

        var paid = complete(journal, toll(ANNA));
        var open = toll(ANNA);
        assertTrue(journal.accept(open));
        assertTrue(journal.hasQuests());
        assertEquals(said(beta4()), said(save(journal.part(false))), "a quest got into the older version's file, or something fell out");

        var quests = save(journal.part(true));
        assertEquals(List.of(1, 1, 1), List.of(quests.getAsJsonArray("Active").size(), quests.getAsJsonArray("Completed").size(), quests.getAsJsonArray("Scores").size()));
        // The older version loads its part, finishes Ben's job and saves; the quests file lies there untouched.
        var old = journal(save(journal.part(false)));
        assertEquals(List.of(2450, 1319, 1469), List.of(old.leaderboard("dynamiccontracts:local_courier", 9).getFirst().score(), old.leaderboard("dynamiccontracts:bounty", 9).get(1).score(), old.leaderboard("dynamiccontracts:bounty", 9).getFirst().score()));
        for (var job = old.active(BEN).orElseThrow(); !job.complete(); ) {
            var next = job.advance();
            assertTrue(old.replace(job, next, 20000, "Ben"));
            job = next;
        }
        var back = journal(save(old));
        back.join(journal(quests));
        assertEquals(open, back.active(ANNA).orElseThrow());
        assertEquals(journal.scoreFor(paid.id()), back.scoreFor(paid.id()));
        assertEquals(6, back.allScores().size());
        assertEquals(2, back.completed(BEN).size());
        assertEquals(4, back.completed(ANNA).size());
    }

    @Test void aQuestWaitsForAJobTakenInAnOlderVersion() throws Exception {
        var quest = toll(BEN);
        var quests = new ContractJournal();
        assertTrue(quests.accept(quest));
        var journal = journal(beta4());
        var job = journal.active(BEN).orElseThrow();
        journal.join(quests);

        assertEquals(job, journal.active(BEN).orElseThrow());
        assertTrue(journal.allActive().containsAll(List.of(job, quest)));
        assertTrue(journal.resume(BEN).isEmpty(), "two contracts at once");
        // A fight goes on being counted, and both parts are saved again as they were.
        var hit = finish(quest, "buy_off");
        assertTrue(journal.replace(quest, hit));
        assertFalse(journal.replace(quest, hit));
        assertEquals(List.of(hit), journal.part(true).allActive());
        assertEquals(said(beta4()), said(save(journal.part(false))));

        assertTrue(journal.expire(job));
        assertTrue(journal.hasActive(BEN));
        assertFalse(journal.accept(toll(BEN)), "a new contract in the waiting one's place");
        assertEquals(hit, journal.resume(BEN).orElseThrow());
        assertEquals(hit, journal.active(BEN).orElseThrow());
        assertTrue(journal.resume(BEN).isEmpty());
        assertEquals(List.of(hit), journal.allActive().stream().filter(i -> i.player().equals(BEN)).toList());
    }

    @Test void aRecordThatDoesNotFitIsRefusedWhole() throws Exception {
        var journal = journal(beta4());
        var other = new ContractJournal();
        assertTrue(other.accept(toll(ANNA)));
        assertTrue(other.accept(journal.active(BEN).orElseThrow()));
        assertThrows(IllegalArgumentException.class, () -> journal.join(other));
        assertEquals(said(beta4()), said(save(journal)));
    }
}
