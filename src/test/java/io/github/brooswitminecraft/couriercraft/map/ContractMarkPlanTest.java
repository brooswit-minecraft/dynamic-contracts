package io.github.brooswitminecraft.couriercraft.map;

import com.google.gson.JsonParser;
import io.github.brooswitminecraft.couriercraft.contracts.ContractCatalog;
import io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance.Target;
import io.github.brooswitminecraft.couriercraft.dispatcher.DeliveryContract;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContractMarkPlanTest {
    private static final Path CONTRACTS = Path.of("src/main/resources/data/dynamiccontracts/dynamic_contracts/contracts");
    private static final String LAND = "minecraft:overworld";
    private static final Target SOURCE = new Target(LAND, 0, 64, 0, UUID.randomUUID(), 0, 0);

    @Test
    void aParcelLeadsFromItsPickupToItsDestination() throws IOException {
        var recipient = new Target(LAND, 40, 70, 9, UUID.randomUUID(), 0, 0);
        var job = accept("local_courier", Map.of("source", SOURCE, "recipient", recipient));
        assertEquals(List.of("PICKUP* 0 0", "DESTINATION 40 9"), places(job));
        assertEquals("Local delivery: Collect sealed parcel", ContractMarkPlan.of(job).get(0).name());
        assertEquals("Local delivery: destination", ContractMarkPlan.of(job).get(1).name());
        assertTrue(ContractMarkPlan.of(job).get(1).exactHeight());
        String destination = ContractMarkPlan.of(job).get(1).id();

        job = job.advance();
        assertEquals(List.of("DESTINATION* 40 9"), places(job));
        assertEquals(destination, ContractMarkPlan.of(job).get(0).id());
        assertEquals("Local delivery: Deliver parcel to marked villager", ContractMarkPlan.of(job).get(0).name());

        // The reward comes by itself, so there is nowhere left to go.
        assertEquals(List.of(), places(job.advance()));
        assertEquals(List.of(), places(job.advance().advance()));
    }

    @Test
    void aVillageIsMarkedWhereItsVillagerIsFound() throws IOException {
        var pickup = new Target(LAND, 500, 64, 0, null, 1, 0);
        var recipient = new Target(LAND, 900, 64, 80, null, 2, 0);
        var job = accept("regional_courier", Map.of("source", SOURCE, "pickup", pickup, "recipient", recipient));
        assertEquals(List.of("PICKUP* 500 0", "DESTINATION 900 80"), places(job));
        assertFalse(ContractMarkPlan.of(job).get(0).exactHeight());
        String id = ContractMarkPlan.of(job).get(0).id();

        job = job.advance().bindCurrent(UUID.randomUUID(), 512, 71, 7);
        assertEquals(List.of("PICKUP* 512 7", "DESTINATION 900 80"), places(job));
        assertTrue(ContractMarkPlan.of(job).get(0).exactHeight());
        assertEquals(id, ContractMarkPlan.of(job).get(0).id());

        assertEquals(List.of("DESTINATION* 900 80"), places(job.advance()));
    }

    @Test
    void aRaceShowsTheNextCheckpointAndTheFinish() throws IOException {
        var job = accept("local_circuit", Map.of("source", SOURCE, "p1", at(50, 0), "p2", at(50, 50), "p3", at(0, 50)));
        for (String checkpoint : List.of("50 0", "50 50", "0 50")) {
            assertEquals(List.of("DESTINATION 0 0", "OBJECTIVE* " + checkpoint), places(job));
            job = job.advance();
        }
        assertEquals(List.of("DESTINATION* 0 0"), places(job));
    }

    @Test
    void aBountyLeadsToItsSiteAndBack() throws IOException {
        var job = accept("bounty", Map.of("source", SOURCE, "site", at(60, 80)));
        assertEquals(List.of("DESTINATION 0 0", "OBJECTIVE* 60 80"), places(job));
        var moved = job.advance().nearer(50);
        assertEquals(List.of("DESTINATION 0 0", "OBJECTIVE* 30 40"), places(moved));
        assertEquals(List.of("DESTINATION* 0 0"), places(moved.advance().advance()));
    }

    /** Every bundled contract, at every step: one current mark, at the very place the contract asks for, and no two alike. */
    @Test
    void theCurrentMarkIsAlwaysTheStepsOwnPlace() throws IOException {
        try (var files = Files.list(CONTRACTS)) {
            for (Path file : files.toList()) {
                var definition = definition(file);
                Map<String, Target> targets = new HashMap<>();
                for (String key : definition.selectors().keySet()) targets.put(key, key.equals("source") ? SOURCE : at(100 * (targets.size() + 1), 30));
                var job = ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), definition, targets, 200, 5);
                for (; !job.complete(); job = job.advance()) {
                    var marks = ContractMarkPlan.of(job);
                    if (job.current().step().action() == ContractDefinition.Action.REWARD) {
                        assertEquals(List.of(), marks, file.toString());
                        continue;
                    }
                    var now = marks.stream().filter(ContractMark::current).toList();
                    assertEquals(1, now.size(), file + " " + marks);
                    var target = job.current().target();
                    assertEquals(List.of(target.dimension(), target.x(), target.y(), target.z()),
                            List.of(now.getFirst().dimension(), now.getFirst().x(), now.getFirst().y(), now.getFirst().z()));
                    assertEquals(marks.size(), new HashSet<>(marks.stream().map(ContractMark::id).toList()).size());
                    assertEquals(marks.size(), new HashSet<>(marks.stream().map(mark -> mark.x() + " " + mark.z()).toList()).size());
                    assertTrue(marks.size() <= 3);
                }
                assertEquals(List.of(), ContractMarkPlan.of(job));
            }
        }
    }

    @Test
    void theSamePlaceInAnotherDimensionIsAnotherPlace() throws IOException {
        var job = accept("local_courier", Map.of("source", SOURCE, "recipient", new Target("minecraft:the_nether", 0, 64, 0, null, 0, 0)));
        assertEquals(List.of(LAND, "minecraft:the_nether"), ContractMarkPlan.of(job).stream().map(ContractMark::dimension).toList());
    }

    @Test
    void oneVillagerAboveAnotherIsAnotherPlace() throws IOException {
        var upstairs = new Target(LAND, 0, 69, 0, UUID.randomUUID(), 0, 0);
        assertEquals(List.of("PICKUP* 0 0", "DESTINATION 0 0"), places(accept("local_courier", Map.of("source", SOURCE, "recipient", upstairs))));
        // A planned height is a guess, so it makes no second place.
        var planned = new Target(LAND, 0, 69, 0, null, 0, 0);
        assertEquals(List.of("PICKUP* 0 0"), places(accept("local_courier", Map.of("source", SOURCE, "recipient", planned))));
    }

    @Test
    void aQuestShowsNoPlaceOfAWayNotTaken() throws IOException {
        var places = Map.of("issuer", SOURCE, "hill", at(50, 0), "river", at(0, 90), "friend", at(10, 10));
        for (String way : List.of("hill", "river")) {
            var quest = quest("crossroads", places);
            assertEquals(List.of("PICKUP* 0 0", "DESTINATION 10 10"), places(quest));
            quest = finish(quest, "collect");
            assertEquals(List.of("DESTINATION 10 10", "OBJECTIVE* 50 0"), places(quest));
            quest = finish(quest, way);
            assertEquals(List.of("DESTINATION* 10 10"), places(quest));
            quest = finish(quest, "deliver");
            assertEquals(List.of(), places(quest));
            assertEquals(List.of(), places(finish(quest, "pay")));
        }
    }

    @Test
    void aQuestDoneInAnyOrderShowsWhatIsLeft() throws IOException {
        var quest = quest("survey", Map.of("issuer", SOURCE, "north", at(0, -40), "east", at(40, 0), "south", at(0, 40)));
        assertEquals(List.of("DESTINATION 0 0", "OBJECTIVE* 0 -40"), places(quest));
        quest = finish(quest, "north");
        assertEquals(List.of("DESTINATION 0 0", "OBJECTIVE* 40 0"), places(quest));
        quest = finish(finish(quest, "south"), "east");
        assertEquals(List.of("DESTINATION* 0 0"), places(quest));
    }

    @Test
    void aBadEndingIsNoDestination() throws IOException {
        var quest = quest("second_chance", Map.of("issuer", SOURCE, "gate", at(40, 0), "tunnel", at(0, 40)));
        assertEquals(List.of("DESTINATION* 40 0"), places(quest));
        quest = quest.fail(n(quest, "gate"), 2000);
        assertEquals(List.of("DESTINATION* 0 40"), places(quest));
        assertEquals(List.of(), places(quest.fail(n(quest, "tunnel"), 4000)));
    }

    @Test
    void aFightThatIsPaidOffIsNoLongerMarked() throws IOException {
        var quest = quest("toll", Map.of("issuer", SOURCE, "road", at(40, 0)));
        assertEquals(List.of("DESTINATION 0 0", "OBJECTIVE* 40 0"), places(quest));
        assertEquals(List.of("DESTINATION* 0 0"), places(finish(quest, "buy_off")));
    }

    private static ContractInstance quest(String name, Map<String, Target> places) throws IOException {
        var json = Files.readString(Path.of("src/gametest/resources/data/questtest/dynamic_contracts/contracts", name + ".json"));
        var definition = ContractCatalog.parseContract("questtest:" + name, JsonParser.parseString(json));
        return ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), definition, places, 1000, 1, SOURCE);
    }

    private static int n(ContractInstance quest, String name) {
        return IntStream.range(0, quest.steps().size()).filter(n -> quest.quest().nodes().get(n).name().equals(name)).findFirst().orElseThrow();
    }

    private static ContractInstance finish(ContractInstance quest, String name) {
        return quest.finish(n(quest, name), 1010);
    }

    @Test
    void aJobFromBeforeTheStepsKeepsItsDestination() {
        var old = new DeliveryContract(UUID.randomUUID(), UUID.randomUUID(), LAND, 1, 2, 300, 64, -40, 0.5, 10, 77, 9000);
        var marks = ContractMarkPlan.of(old);
        assertEquals(1, marks.size());
        assertTrue(marks.getFirst().current());
        assertEquals("300 -40", marks.getFirst().x() + " " + marks.getFirst().z());
    }

    @Test
    void aLongNameIsCut() {
        assertEquals(ContractMark.MAX_NAME, new ContractMark("a", ContractMark.Role.PICKUP, true, LAND, 0, 0, 0, false, "x".repeat(5000)).name().length());
    }

    private static List<String> places(ContractInstance job) {
        List<String> places = new ArrayList<>();
        for (ContractMark mark : ContractMarkPlan.of(job)) places.add(mark.role() + (mark.current() ? "* " : " ") + mark.x() + " " + mark.z());
        return places;
    }

    private static Target at(int x, int z) {
        return new Target(LAND, x, 64, z, null, 0, 0);
    }

    private static ContractInstance accept(String contract, Map<String, Target> targets) throws IOException {
        return ContractInstance.materialize(UUID.randomUUID(), UUID.randomUUID(), definition(CONTRACTS.resolve(contract + ".json")), targets, 200, 3);
    }

    private static ContractDefinition definition(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            return ContractCatalog.parseContract(file.getFileName().toString(), reader);
        }
    }
}
