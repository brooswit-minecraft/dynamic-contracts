package io.github.brooswitminecraft.couriercraft.contracts;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The rules of named objectives, on the same quests that the game tests play. */
class QuestTest {
    private static final Path DATA = Path.of("src/gametest/resources/data/questtest/dynamic_contracts/contracts");
    private static final long NOW = 1000;

    private static String text(String name) throws Exception { return Files.readString(DATA.resolve(name + ".json")); }
    private static ContractDefinition parse(String json) { return ContractCatalog.parseContract("questtest:quest", JsonParser.parseString(json)); }
    private static ContractInstance.Target at(int x, int z) { return new ContractInstance.Target("minecraft:overworld", x, 64, z, null, 0, 0); }
    private static ContractInstance.Target issuer() { return new ContractInstance.Target("minecraft:overworld", 0, 64, 0, UUID.randomUUID(), 0, 0); }

    private static ContractInstance start(String name, Map<String, ContractInstance.Target> places) throws Exception {
        Map<String, ContractInstance.Target> targets = new HashMap<>(places);
        targets.putIfAbsent("issuer", issuer());
        return ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), parse(text(name)), targets, NOW, 1, targets.get("issuer"));
    }
    private static int n(ContractInstance quest, String name) {
        return quest.quest().nodes().stream().map(Quest.Node::name).toList().indexOf(name);
    }
    private static List<String> open(ContractInstance quest) {
        return quest.open().stream().map(n -> quest.quest().nodes().get(n).name()).toList();
    }
    private static ContractInstance finish(ContractInstance quest, String name, long now) { return quest.finish(n(quest, name), now); }
    /** What a restart does. */
    private static ContractInstance reload(ContractInstance quest) {
        var loaded = ContractCatalog.GSON.fromJson(ContractCatalog.GSON.toJson(quest), ContractInstance.class);
        assertEquals(quest, loaded);
        return loaded;
    }

    @Test void aChoiceClosesTheOtherWayAndEitherWayGetsPaidOnce() throws Exception {
        for (String way : List.of("hill", "river")) {
            var quest = start("crossroads", Map.of("hill", at(50, 0), "river", at(0, 90), "friend", at(10, 10)));
            var journal = new ContractJournal();
            assertTrue(journal.accept(quest));
            for (String next : List.of("collect", way, "deliver", "pay")) {
                assertTrue(open(quest).contains(next), next + " isn't open in " + open(quest));
                var after = reload(finish(quest, next, NOW + 10));
                assertTrue(journal.replace(quest, after, NOW + 10, "Player"));
                assertFalse(journal.replace(quest, after, NOW + 10, "Player"), "the same step counted twice");
                quest = after;
            }
            String other = way.equals("hill") ? "river" : "hill";
            assertEquals(Quest.State.CLOSED, quest.quest().state(n(quest, other)));
            assertTrue(quest.complete());
            assertEquals(1, journal.completed(quest.player()).size());
            // One checkpoint, not the two in the data; the distance is what the board promised, on either way.
            assertEquals(100 + (int) (50 + Math.hypot(40, 10)) + 20, journal.scoreFor(quest.id()).orElseThrow().score());
            var reopened = new ContractJournal();
            reopened.restore(journal.allActive(), journal.allCompleted(), journal.allScores(), false);
            assertEquals(journal.allScores(), reopened.allScores());
        }
    }

    @Test void openObjectivesCanBeDoneInAnyOrderAndExtrasOnlyAddScore() throws Exception {
        Map<String, ContractInstance.Target> places = Map.of("north", at(0, -40), "east", at(40, 0), "south", at(0, 40));
        var quest = start("survey", places);
        assertEquals(List.of("north", "east", "south", "bread"), open(quest));
        quest = finish(finish(quest, "south", NOW + 1), "north", NOW + 2);
        assertEquals(List.of("east", "bread"), open(reload(quest)));
        assertEquals("east", quest.quest().nodes().get(quest.cursor()).name());
        var plain = finish(finish(finish(quest, "east", NOW + 3), "report", NOW + 4), "pay", NOW + 5);
        var extra = finish(finish(finish(finish(quest, "bread", NOW + 3), "east", NOW + 3), "report", NOW + 4), "pay", NOW + 5);
        assertTrue(plain.complete() && extra.complete());
        assertEquals(plain.reward(), extra.reward());
        assertEquals(160, plain.scoring().score(plain, NOW + 5));
        assertEquals(175, extra.scoring().score(extra, NOW + 5));
        var early = quest;
        assertThrows(IllegalStateException.class, () -> finish(early, "report", NOW + 3));
        assertThrows(IllegalStateException.class, () -> finish(early, "north", NOW + 3));
    }

    @Test void aMissedTimeOpensTheOtherWayAndTheBadEndingFailsTheContract() throws Exception {
        var quest = start("second_chance", Map.of("gate", at(40, 0), "tunnel", at(0, 40)));
        int gate = n(quest, "gate"), tunnel = n(quest, "tunnel");
        assertFalse(quest.late(gate, NOW + 1200));
        assertTrue(quest.late(gate, NOW + 1201));
        assertFalse(quest.late(tunnel, NOW + 5000), "an objective that isn't open yet has no time to miss");
        var inTime = finish(quest, "gate", NOW + 1200);
        assertEquals(List.of("pay"), open(inTime));
        assertEquals(Quest.State.CLOSED, inTime.quest().state(tunnel));
        assertFalse(inTime.failed());

        var journal = new ContractJournal();
        assertTrue(journal.accept(quest));
        var second = reload(quest.fail(gate, NOW + 1300));
        assertFalse(second.failed());
        assertEquals(List.of("tunnel"), open(second));
        assertFalse(second.late(tunnel, NOW + 2500), "the second time starts when the first way is lost");
        assertFalse(journal.fail(quest, second), "a quest that goes on was ended");
        assertTrue(journal.replace(quest, second));
        var saved = finish(second, "tunnel", NOW + 2000);
        assertEquals(List.of("pay"), open(saved));

        var lost = second.fail(tunnel, NOW + 2600);
        assertTrue(lost.failed());
        assertEquals("Both ways in are shut.", lost.failure());
        assertFalse(journal.replace(second, lost), "a failed contract stayed active");
        assertTrue(journal.fail(second, lost));
        assertFalse(journal.fail(second, lost));
        assertTrue(journal.active(quest.player()).isEmpty() && journal.completed(quest.player()).isEmpty() && journal.allScores().isEmpty());
        assertFalse(new ContractJournal().accept(lost));
    }

    @Test void withoutABadEndingTheLostRewardFailsTheContract() {
        var quest = instance("""
                "race": {"action": "checkpoint", "target": "issuer", "limit_ticks": 100, "description": "Be quick"},
                "extra": {"action": "checkpoint", "target": "issuer", "limit_ticks": 100, "description": "Be quick here too"},
                "pay": {"action": "reward", "target": "issuer", "after": "race", "description": "Paid"}""");
        var extraMissed = quest.fail(1, NOW + 101);
        assertFalse(extraMissed.failed(), "missing an extra ended the contract");
        var lost = extraMissed.fail(0, NOW + 102);
        assertTrue(lost.failed());
        assertEquals("Not in time: Be quick", lost.failure());
    }

    @Test void aGroupIsBoundAndCountedInsideAWay() throws Exception {
        var quest = start("toll", Map.of("road", at(40, 0)));
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest));
        var near = journal.nearer(quest, n(quest, "fight"), 10).orElseThrow();
        assertEquals(30, near.steps().get(n(quest, "win")).target().x());
        assertEquals(near.quest(), quest.quest());
        int fight = n(quest, "fight");
        List<UUID> group = List.of(quest.member(fight, 0), quest.member(fight, 1));
        var met = reload(near.encounter(n(quest, "fight"), group, NOW + 5));
        assertEquals(List.of("win"), open(met));
        assertTrue(journal.replace(near, met));
        var one = met.defeat(group.getFirst());
        assertTrue(journal.replace(met, one));
        assertFalse(one.allDefeated());
        var both = reload(one.defeat(group.getLast()));
        assertTrue(both.allDefeated());
        var done = finish(finish(finish(both, "win", NOW + 9), "home", NOW + 9), "pay", NOW + 9);
        assertEquals(160, done.scoring().score(done, NOW + 9));
        var bought = finish(finish(finish(quest, "buy_off", NOW + 9), "home", NOW + 9), "pay", NOW + 9);
        assertEquals(104, bought.scoring().score(bought, NOW + 9));
    }

    @Test void twoGroupsAreToldApart() throws Exception {
        var quest = start("two_camps", Map.of("hill", at(40, 0), "woods", at(90, 0)));
        int hill = n(quest, "hill_camp"), woods = n(quest, "woods_camp");
        assertEquals(List.of("hill_camp", "woods_camp"), open(quest));
        assertThrows(IllegalStateException.class, () -> quest.encounter(hill, List.of(quest.member(hill, 0), quest.member(woods, 0)), NOW), "another group came");
        var first = reload(quest.encounter(woods, List.of(quest.member(woods, 0)), NOW));
        assertEquals(List.of("hill_camp", "clear_woods"), open(first));
        assertFalse(first.allDefeated(hill), "a group that never came is defeated");
        var cleared = reload(first.defeat(first.member(woods, 0)));
        assertTrue(cleared.allDefeated(woods));
        var both = reload(cleared.encounter(hill, List.of(cleared.member(hill, 0), cleared.member(hill, 1)), NOW + 5));
        assertTrue(both.allDefeated(woods), "the second group brought the first one back");
        assertFalse(both.allDefeated(hill) || both.allDefeated());
        assertEquals(List.of(3, both.members(hill), both.members(woods)), List.of(both.spawned().size(), List.of(both.member(hill, 0), both.member(hill, 1)), List.of(both.member(woods, 0))));
        assertEquals(List.of(hill, woods, -1), List.of(both.groupOf(both.member(hill, 1)), both.groupOf(both.member(woods, 0)), both.groupOf(UUID.randomUUID())));
        assertNotEquals(both.proof(hill), both.proof(woods));
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest) && journal.replace(quest, first) && journal.replace(first, cleared) && journal.replace(cleared, both));

        assertTrue(both.wantsProof(woods));
        var given = finish(finish(both, "clear_woods", NOW + 6), "woods_proof", NOW + 6);
        assertFalse(given.wantsProof(woods), "one proof is wanted twice");
        assertTrue(given.wantsProof(hill));
        assertEquals(List.of("clear_hill"), open(given));
        assertFalse(given.late(n(quest, "clear_hill"), NOW + 6005));
        assertTrue(given.late(n(quest, "clear_hill"), NOW + 6006));
        assertTrue(given.fail(n(quest, "clear_hill"), NOW + 6006).failed());
    }

    @Test void aPlainListKeepsTheIdsOfItsGroupAndProof() throws Exception {
        var definition = ContractCatalog.parseContract("bounty", Files.newBufferedReader(Path.of("src/main/resources/data/dynamiccontracts/dynamic_contracts/contracts/bounty.json")));
        var home = issuer();
        var plain = ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), definition, Map.of("source", home, "site", at(60, 0)), NOW, 1);
        while (plain.current().step().action() != ContractDefinition.Action.SPAWN_ENCOUNTER) plain = plain.advance();
        int at = plain.cursor(), count = plain.current().step().count();
        List<UUID> group = new ArrayList<>();
        for (int k = 0; k < count; k++) {
            group.add(UUID.nameUUIDFromBytes((plain.id() + ":encounter:" + k).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals(group.get(k), plain.member(at, k));
        }
        assertEquals(UUID.nameUUIDFromBytes((plain.id() + ":proof").getBytes(java.nio.charset.StandardCharsets.UTF_8)), plain.proof(at));
        var met = reload(plain.encounter(at, group, NOW));
        for (UUID member : group) {
            assertFalse(met.allDefeated(at));
            assertEquals(at, met.groupOf(member));
            met = met.defeat(member);
        }
        assertTrue(met.allDefeated(at) && met.wantsProof(at));
        for (int k = 0; k < met.steps().size(); k++) assertEquals(at, met.group(k));
    }

    @Test void oneSelectorStaysOneVillager() {
        var definition = parse(quest("""
                "ask": {"action": "take_parcel", "target": "elder", "radius": 8, "description": "Ask"},
                "walk": {"action": "checkpoint", "target": "issuer", "after": "ask", "description": "Walk"},
                "answer": {"action": "give_parcel", "target": "elder", "radius": 8, "after": "walk", "of": "ask", "description": "Answer"},
                "pay": {"action": "reward", "target": "issuer", "after": "answer", "description": "Paid"}"""));
        var quest = ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), definition, Map.of("issuer", issuer(), "elder", at(300, 0)), NOW, 1, issuer());
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest));
        UUID elder = UUID.randomUUID();
        var bound = reload(quest.bind(0, elder, 305, 70, 2));
        assertTrue(journal.bind(quest, bound));
        assertEquals(elder, bound.steps().get(2).target().participant());
        var later = finish(finish(bound, "ask", NOW + 1), "walk", NOW + 2);
        assertThrows(IllegalStateException.class, () -> later.bind(2, UUID.randomUUID(), 300, 64, 0), "the villager was replaced");
        assertThrows(IllegalStateException.class, () -> quest.bind(2, elder, 300, 64, 0), "bound before it was open");
    }

    private static ContractInstance.Target somebody(int x, int z) { return new ContractInstance.Target("minecraft:overworld", x, 64, z, UUID.randomUUID(), 0, 0); }
    private static ContractInstance follow(ContractJournal journal, ContractInstance was, ContractInstance next) {
        assertTrue(journal.follow(was, next));
        assertEquals(next, journal.active(next.player()).orElseThrow());
        return reload(next);
    }

    @Test void anEscortLeadsTheSameVillagerFromTheStartToTheInn() throws Exception {
        var traveller = somebody(10, 0);
        var quest = start("homeward", Map.of("traveller", traveller, "inn", at(50, 0)));
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest));
        assertEquals(100, quest.plannedDistance(), "by the villager to the inn and back");
        assertEquals(traveller, quest.marker(0), "first to the villager");
        quest = follow(journal, quest, quest.walk(0, Quest.Walk.FOLLOWS));
        assertEquals(at(50, 0), quest.marker(0), "then to the inn");
        quest = follow(journal, quest, quest.seen(0, "minecraft:overworld", 20, 65, 1).walk(0, Quest.Walk.BEHIND));
        assertEquals(20, quest.marker(0).x(), "back to where they were last seen");
        assertEquals(traveller.participant(), quest.quest().wards().getFirst().person());
        quest = follow(journal, quest, quest.walk(0, Quest.Walk.FOLLOWS));
        var led = finish(quest, "lead", NOW + 100);
        assertFalse(journal.follow(quest, led), "a step was done as if it were a walk");
        assertTrue(journal.replace(quest, led, NOW + 100, "Player"));
        assertEquals(Quest.Walk.OWN, led.quest().wards().getFirst().walk(), "still led after the arrival");
        assertFalse(led.quest().matters(0));
        assertThrows(IllegalStateException.class, () -> led.lose(0, Quest.Loss.DEAD), "a death after the arrival counts");
        assertThrows(IllegalStateException.class, () -> led.walk(0, Quest.Walk.FOLLOWS));
        var paid = finish(finish(led, "back", NOW + 200), "pay", NOW + 200);
        assertEquals(150, paid.scoring().score(paid, NOW + 200));
        assertTrue(paid.scoring().rule().endsWith("+50/escort"));
    }

    @Test void nobodyTakesThePlaceOfAVillager() throws Exception {
        var quest = start("homeward", Map.of("traveller", somebody(10, 0), "inn", at(50, 0)));
        var other = start("homeward", Map.of("traveller", somebody(10, 0), "inn", at(50, 0)));
        assertThrows(IllegalStateException.class, () -> quest.quest().with(0, other.quest().wards().getFirst()));
        assertThrows(IllegalStateException.class, () -> quest.meet(0, UUID.randomUUID(), 10, 64, 0));
        var saved = JsonParser.parseString(ContractCatalog.GSON.toJson(quest)).getAsJsonObject();
        saved.getAsJsonObject("quest").getAsJsonArray("wards").get(0).getAsJsonObject().getAsJsonObject("at").addProperty("participant", UUID.randomUUID().toString());
        var swapped = ContractCatalog.GSON.fromJson(saved, ContractInstance.class);
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest));
        assertFalse(journal.follow(quest, swapped) || journal.bind(quest, swapped) || journal.replace(quest, swapped) || journal.fail(quest, swapped));
        assertEquals(quest, journal.active(quest.player()).orElseThrow());
    }

    @Test void aLossEndsTheContractOnceAndOnlyADeathIsAFailure() throws Exception {
        for (var loss : Quest.Loss.values()) {
            var quest = start("homeward", Map.of("traveller", somebody(10, 0), "inn", at(50, 0)));
            var journal = new ContractJournal();
            assertTrue(journal.accept(quest));
            var over = quest.lose(0, loss);
            assertTrue(over.failed());
            assertEquals(loss == Quest.Loss.GONE, over.blameless());
            assertFalse(journal.follow(quest, over) || journal.replace(quest, over, NOW + 1, "Player"), "a loss passed for something else");
            assertTrue(journal.fail(quest, over));
            assertFalse(journal.fail(quest, over));
            assertFalse(journal.hasActive(quest.player()) || journal.scoreFor(quest.id()).isPresent() || !journal.completed(quest.player()).isEmpty());
        }
    }

    @Test void somebodyCanHaveToLiveWithoutBeingLed() throws Exception {
        var quest = start("herbs", Map.of("healer", somebody(5, 0), "woods", at(40, 0)));
        assertTrue(quest.lose(0, Quest.Loss.DEAD).failed());
        assertThrows(IllegalStateException.class, () -> quest.walk(0, Quest.Walk.FOLLOWS), "led without an escort");
        var last = finish(quest, "herbs", NOW + 1);
        assertTrue(last.lose(0, Quest.Loss.DEAD).failed(), "kept alive only at the start");
        assertFalse(finish(finish(last, "back", NOW + 2), "pay", NOW + 2).quest().matters(0));
    }

    @Test void aVillagerFromElsewhereIsMetOnceForEveryObjective() throws Exception {
        var quest = start("pilgrim", Map.of("pilgrim", at(300, 0), "bridge", at(20, 0), "ford", at(20, 20)));
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest));
        assertThrows(IllegalArgumentException.class, () -> quest.walk(0, Quest.Walk.FOLLOWS), "led before anybody was met");
        assertThrows(IllegalArgumentException.class, () -> quest.lose(0, Quest.Loss.DEAD), "nobody died");
        var pilgrim = UUID.randomUUID();
        var met = reload(quest.meet(n(quest, "ford"), pilgrim, 310, 70, 3));
        assertTrue(journal.bind(quest, met));
        assertEquals(1, met.quest().wards().size());
        assertThrows(IllegalStateException.class, () -> met.meet(0, UUID.randomUUID(), 310, 70, 3));
        var walking = follow(journal, met, met.walk(0, Quest.Walk.FOLLOWS));
        var half = finish(walking, "ford", NOW + 5);
        assertEquals(List.of("home"), open(half));
        assertEquals(Quest.Walk.FOLLOWS, half.quest().wards().getFirst().walk(), "the next escort goes on with the same walk");
        var paid = finish(finish(half, "home", NOW + 6), "pay", NOW + 6);
        assertEquals(150, paid.scoring().score(paid, NOW + 6) - paid.scoring().score(half, NOW + 6) + 100, "one more escort");
    }

    @Test void anEscortHasAHeightAlsoInOlderSaves() throws Exception {
        var quest = start("homeward", Map.of("traveller", somebody(10, 0), "inn", at(50, 0)));
        assertEquals(Quest.Node.HEIGHT, quest.quest().nodes().get(n(quest, "lead")).height());
        assertEquals(0, quest.quest().nodes().get(n(quest, "back")).height());
        var saved = JsonParser.parseString(ContractCatalog.GSON.toJson(quest)).getAsJsonObject();
        saved.getAsJsonObject("quest").getAsJsonArray("nodes").forEach(node -> node.getAsJsonObject().remove("height"));
        assertEquals(quest, ContractCatalog.GSON.fromJson(saved, ContractInstance.class));
        String lead = "\"a\": {\"action\": \"escort\", \"who\": \"elder\", \"target\": \"issuer\", \"height\": 3, \"description\": \"Lead\"}, ";
        assertEquals(3, parse(quest(lead + "\"pay\": {\"action\": \"reward\", \"target\": \"issuer\", \"after\": \"a\", \"description\": \"Paid\"}")).objectives().getFirst().height());
    }

    @Test void newsForAnAbsentPlayerIsKeptAndToldOnce() throws Exception {
        var quest = start("homeward", Map.of("traveller", somebody(10, 0), "inn", at(50, 0)));
        var journal = new ContractJournal();
        assertTrue(journal.accept(quest) && journal.fail(quest, quest.lose(0, Quest.Loss.DEAD)));
        journal.tell(quest.player(), "Dead");
        assertTrue(journal.hasQuests(), "nothing left to save");
        assertTrue(journal.part(false).allNews().isEmpty(), "news in the file that older versions read");
        var reopened = new ContractJournal();
        reopened.join(journal.part(false));
        reopened.join(journal.part(true));
        assertEquals(List.of("Dead"), reopened.told(quest.player()));
        assertEquals(List.of(), reopened.told(quest.player()));
    }

    @Test void brokenEscortsAreRefusedWithTheirReason() {
        String pay = "\"pay\": {\"action\": \"reward\", \"target\": \"issuer\", \"after\": \"a\", \"description\": \"Paid\"}";
        String lead = "\"a\": {\"action\": \"escort\", \"who\": \"elder\", \"target\": \"issuer\", \"limit_ticks\": 100, \"description\": \"Lead\"}, ";
        assertDoesNotThrow(() -> parse(quest(lead + pay)));
        refused("must name in who", lead.replace("\"who\": \"elder\", ", "") + pay);
        refused("leads nobody", node("a", "\"who\": \"elder\"") + pay);
        refused("doesn't pick a villager", lead.replace("elder", "issuer") + pay);
        refused("Bad height", lead.replace("\"limit_ticks\": 100", "\"height\": 0") + pay);
        refused("Bad height", lead.replace("\"limit_ticks\": 100", "\"height\": 65") + pay);
        refused("Bad height", node("a", "\"height\": 8") + pay);
        refused("to themselves", lead.replace("\"target\": \"issuer\"", "\"target\": \"elder\"") + pay);
        refused("can't make up for", lead + node("b", "\"after\": {\"failed\": \"a\"}") + pay);
        String kept = quest(node("a", "") + pay).replaceFirst("\\{", "{\"keep_alive\": [\"elder\"], ");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> parse(kept)).getMessage().contains("Nobody ever meets elder"));
        assertThrows(IllegalArgumentException.class, () -> parse(kept.replace("[\"elder\"]", "[\"nobody\"]")));
        assertThrows(IllegalArgumentException.class, () -> parse(quest("").replace("\"objectives\": {}", """
                "steps": [{"action": "escort", "target": "issuer", "description": "No"}, {"action": "reward", "target": "issuer", "description": "Paid"}]""")));
    }

    @Test void everyRewardPathMustMeetARemoteKeptVillager() {
        String escort = "\"a\": {\"action\": \"escort\", \"who\": \"elder\", \"target\": \"issuer\", \"choice\": \"way\", \"description\": \"Lead\"}, ";
        String skip = node("b", "\"choice\": \"way\"");
        String pay = "\"pay\": {\"action\": \"reward\", \"target\": \"issuer\", \"after\": {\"any\": [\"a\", \"b\"]}, \"description\": \"Paid\"}";
        String optional = quest(escort + skip + pay);
        assertDoesNotThrow(() -> parse(optional), "optional escorts are allowed");
        String kept = optional.replaceFirst("\\{", "{\"keep_alive\": [\"elder\"], ");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> parse(kept)).getMessage().contains("reward path never meets elder"));
        String otherEscort = escort.replace("\"a\"", "\"b\"");
        String both = quest(escort + otherEscort + pay).replaceFirst("\\{", "{\"keep_alive\": [\"elder\"], ");
        var def = assertDoesNotThrow(() -> parse(both), "either branch can meet the same ward");
        var source = issuer();
        var unbound = ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), def,
                Map.of("issuer", source, "elder", at(300, 0)), NOW, 1, source);
        var closed = unbound.finish(0, NOW + 1); // even if a caller incorrectly completes an unbound escort
        assertFalse(closed.quest().keptReadyForReward());
        assertThrows(IllegalStateException.class, () -> closed.finish(2, NOW + 2));
        var bound = unbound.meet(1, UUID.randomUUID(), 300, 64, 0).finish(1, NOW + 1);
        assertTrue(bound.quest().keptReadyForReward());
        assertTrue(bound.finish(2, NOW + 2).complete());
    }

    @Test void questsSavedBeforeEscortsStillLoad() throws Exception {
        var quest = start("survey", Map.of("north", at(0, -40), "east", at(40, 0), "south", at(0, 40)));
        var saved = JsonParser.parseString(ContractCatalog.GSON.toJson(quest)).getAsJsonObject();
        assertFalse(saved.getAsJsonObject("scoring").has("perEscort"));
        saved.getAsJsonObject("quest").remove("wards");
        for (var node : saved.getAsJsonObject("quest").getAsJsonArray("nodes")) node.getAsJsonObject().remove("who");
        assertEquals(quest, ContractCatalog.GSON.fromJson(saved, ContractInstance.class));
    }

    @Test void payGoesByTheShortestWay() throws Exception {
        var quest = start("crossroads", Map.of("hill", at(50, 0), "river", at(0, 90), "friend", at(0, 0)));
        assertEquals(100, quest.plannedDistance());
        assertEquals(14, quest.reward());
    }

    @Test void aSavedStateThatCannotBeIsRefused() throws Exception {
        var quest = start("crossroads", Map.of("hill", at(50, 0), "river", at(0, 90), "friend", at(10, 10)));
        assertThrows(RuntimeException.class, () -> changed(quest, 1, "DONE", 0), "a way was taken before the parcel");
        var taken = finish(finish(quest, "collect", NOW), "hill", NOW);
        assertThrows(RuntimeException.class, () -> changed(taken, 2, "DONE", 3), "both ways of a choice were taken");
        assertThrows(RuntimeException.class, () -> changed(taken, 3, "WAITING", 3), "an objective that should be open waited forever");
        assertThrows(RuntimeException.class, () -> changed(taken, 1, "FAILED", 0), "an objective without a time limit failed");
        assertThrows(RuntimeException.class, () -> changed(taken, 0, "DONE", 0), "the shown step isn't open");
    }
    private static ContractInstance changed(ContractInstance quest, int n, String state, int cursor) {
        JsonObject saved = JsonParser.parseString(ContractCatalog.GSON.toJson(quest)).getAsJsonObject();
        saved.addProperty("cursor", cursor);
        saved.getAsJsonObject("quest").getAsJsonArray("marks").get(n).getAsJsonObject().addProperty("state", state);
        return ContractCatalog.GSON.fromJson(saved, ContractInstance.class);
    }

    @Test void plainStepsAreSavedAndPlayedAsBefore() throws Exception {
        var definition = ContractCatalog.parseContract("circuit", Files.newBufferedReader(Path.of("src/main/resources/data/dynamiccontracts/dynamic_contracts/contracts/local_circuit.json")));
        var target = issuer();
        var plain = ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), definition, Map.of("source", target, "p1", target, "p2", target, "p3", target), NOW, 1);
        assertNull(plain.quest());
        assertFalse(ContractCatalog.GSON.toJson(plain).contains("quest"), "a plain contract is saved in another form than before");
        assertEquals(List.of(0), plain.open());
        assertEquals(plain.advance(), plain.finish(0, NOW));
        assertThrows(IllegalStateException.class, () -> plain.finish(1, NOW));
        assertThrows(IllegalStateException.class, () -> plain.fail(0, NOW));
        assertFalse(plain.failed());
        var journal = new ContractJournal();
        assertTrue(journal.accept(plain));
        assertFalse(journal.replace(plain, plain.advance().advance()), "a step was skipped");
        assertFalse(journal.fail(plain, plain.advance()));
        var quest = start("survey", Map.of("north", at(0, -40), "east", at(40, 0), "south", at(0, 40)));
        assertThrows(IllegalStateException.class, quest::advance);
    }

    @Test void brokenQuestsAreRefusedWithTheirReason() throws Exception {
        String pay = "\"pay\": {\"action\": \"reward\", \"target\": \"issuer\", \"after\": \"a\", \"description\": \"Paid\"}";
        refused("isn't an earlier objective", node("a", "\"after\": \"b\"") + node("b", "") + pay);
        refused("isn't an earlier objective", node("a", "\"after\": \"a\"") + pay);
        refused("no way to fail", node("a", "") + node("b", "\"after\": {\"failed\": \"a\"}") + pay);
        refused("can never open", node("a", "\"choice\": \"x\"") + node("b", "\"choice\": \"x\"") + node("c", "\"after\": [\"a\", \"b\"]") + pay);
        refused("can never open", node("a", "\"choice\": \"x\"") + node("b", "\"choice\": \"x\", \"after\": \"a\"") + pay);
        refused("only one objective", node("a", "\"choice\": \"x\"") + pay);
        refused("twice", node("a", "") + node("b", "\"after\": {\"all\": \"a\", \"any\": \"a\"}") + pay);
        refused("Unknown afer", node("a", "") + node("b", "\"afer\": \"a\"") + pay);
        refused("Unknown condition", node("a", "") + node("b", "\"after\": {\"some\": \"a\"}") + pay);
        refused("must wait", node("a", "") + "\"pay\": {\"action\": \"reward\", \"target\": \"issuer\", \"description\": \"Paid\"}");
        refused("Bad objective name", node("Bad name", "") + pay);
        refused("Bad time limit", node("a", "\"limit_ticks\": 5") + pay);
        refused("no encounter before", node("a", "") + "\"b\": {\"action\": \"defeat_group\", \"target\": \"issuer\", \"after\": \"a\", \"description\": \"Win\"}, " + pay);
        refused("must name the take_parcel", node("a", "") + "\"b\": {\"action\": \"give_parcel\", \"target\": \"issuer\", \"after\": \"a\", \"description\": \"Give\"}, " + pay);
        String camps = camp("a", "issuer") + camp("b", "elder");
        refused("must name the spawn_encounter", camps + win("c", "\"after\": [\"a\", \"b\"]") + pay);
        refused("before a is done", camps + win("c", "\"after\": \"b\", \"of\": \"a\"") + pay);
        refused("no encounter before", camps + node("d", "") + win("c", "\"after\": \"d\", \"of\": \"d\"") + pay);
        refused("need the same item", camp("a", "issuer") + win("c", "\"after\": \"a\"").replace("defeat_group", "return_proof") + win("d", "\"after\": \"a\", \"of\": \"a\"").replace("defeat_group", "return_proof") + pay);
        StringBuilder crowd = new StringBuilder(camp("a", "issuer"));
        for (int k = 0; k < 8; k++) crowd.append(camp("camp" + k, "elder"));
        refused("encounters in one quest", crowd + pay);
        String take = "\"a\": {\"action\": \"take_parcel\", \"target\": \"issuer\", \"description\": \"Take\"}, ";
        refused("before a is done", take + "\"b\": {\"action\": \"give_parcel\", \"target\": \"issuer\", \"of\": \"a\", \"description\": \"Give\"}, " + pay);
        refused("need the same item", take + "\"b\": {\"action\": \"give_parcel\", \"target\": \"issuer\", \"after\": \"a\", \"of\": \"a\", \"description\": \"Give\"}, "
                + "\"c\": {\"action\": \"give_parcel\", \"target\": \"issuer\", \"after\": \"a\", \"of\": \"a\", \"description\": \"Give\"}, " + pay);
        assertThrows(IllegalArgumentException.class, () -> parse(text("survey").replaceFirst("\\{", "{\"steps\": [],")));
        assertThrows(IllegalArgumentException.class, () -> parse(quest("").replace("\"objectives\": {}", """
                "steps": [{"action": "fail", "target": "issuer", "description": "No"}, {"action": "reward", "target": "issuer", "description": "Paid"}]""")));
        StringBuilder many = new StringBuilder();
        for (int k = 0; k < 10; k++) many.append(node("x" + k, "")).append(node("y" + k, "")).append(node("z" + k, "\"after\": {\"any\": [\"x" + k + "\", \"y" + k + "\"]}"));
        many.append("\"pay\": {\"action\": \"reward\", \"target\": \"issuer\", \"after\": [\"z0\",\"z1\",\"z2\",\"z3\",\"z4\",\"z5\",\"z6\",\"z7\",\"z8\",\"z9\"], \"description\": \"Paid\"}");
        refused("ways through", many.toString());
    }
    private static void refused(String reason, String objectives) {
        var error = assertThrows(IllegalArgumentException.class, () -> parse(quest(objectives)), reason);
        assertTrue(error.getMessage().contains(reason), error.getMessage() + " instead of: " + reason);
    }
    private static String camp(String name, String target) {
        return "\"" + name + "\": {\"action\": \"spawn_encounter\", \"target\": \"" + target + "\", \"entity\": \"minecraft:zombie\", \"count\": 1, \"description\": \"Find them\"}, ";
    }
    private static String win(String name, String more) {
        return "\"" + name + "\": {\"action\": \"defeat_group\", \"target\": \"issuer\", " + more + ", \"description\": \"Win\"}, ";
    }
    private static String node(String name, String more) {
        return "\"" + name + "\": {\"action\": \"checkpoint\", \"target\": \"issuer\", \"description\": \"Go\"" + (more.isEmpty() ? "" : ", " + more) + "}, ";
    }
    private static String quest(String objectives) {
        return "{\"title\": \"Quest\", \"description\": \"A quest\", \"selectors\": {\"issuer\": {\"kind\": \"source\"}, \"elder\": {\"kind\": \"neighbor_village\"}}, \"objectives\": {" + objectives + "}}";
    }
    private static ContractInstance instance(String objectives) {
        var issuer = issuer();
        return ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), parse(quest(objectives)), Map.of("issuer", issuer, "elder", at(300, 0)), NOW, 1, issuer);
    }
}
