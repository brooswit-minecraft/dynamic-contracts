package io.github.brooswitminecraft.couriercraft.map;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkSyncTest {
    private static final ContractMark PICKUP = mark("job/pickup", 0, true);
    private static final ContractMark FAR = mark("job/destination", 90, false);
    private static final ContractMark NEAR = mark("job/destination", 90, true);

    private final FakeMap map = new FakeMap();
    private final MarkSync<Map<String, ContractMark>> sync = new MarkSync<>(map);

    @Test
    void marksWaitUntilTheMapIsReady() {
        show(PICKUP, FAR);
        assertEquals(List.of(), map.calls);
        var world = map.open();
        sync.tick();
        assertEquals(Map.of("job/pickup", PICKUP, "job/destination", FAR), world);
    }

    @Test
    void nothingIsDoneTwice() {
        map.open();
        for (int tick = 0; tick < 50; tick++) show(PICKUP, FAR);
        assertEquals(List.of("+job/pickup", "+job/destination"), map.calls);
    }

    @Test
    void aStepForwardChangesOnlyWhatIsDifferent() {
        var world = map.open();
        show(PICKUP, FAR);
        show(NEAR);
        assertEquals(Map.of("job/destination", NEAR), world);
        assertEquals(List.of("+job/pickup", "+job/destination", "-job/pickup", "-job/destination", "+job/destination"), map.calls);
    }

    /** Completed, expired or dropped: the server's list is empty in each case. */
    @Test
    void anEndedContractLeavesNothingBehind() {
        var world = map.open();
        show(PICKUP, FAR);
        show();
        assertTrue(world.isEmpty());
        assertEquals(4, map.calls.size());
    }

    @Test
    void anotherContractReplacesTheFirst() {
        var world = map.open();
        show(PICKUP, FAR);
        var other = mark("next/pickup", 5, true);
        show(other);
        assertEquals(Map.of("next/pickup", other), world);
    }

    /** Leaving empties the list while the old world is still there; the server sends it again after the next login. */
    @Test
    void aReconnectShowsEachMarkOnce() {
        var before = map.open();
        show(PICKUP, FAR);
        show();
        assertTrue(before.isEmpty());
        map.world = null;
        show(PICKUP, FAR);
        var after = map.open();
        sync.tick();
        sync.tick();
        assertEquals(2, after.size());
        assertTrue(before.isEmpty());
    }

    @Test
    void anotherWorldTakesTheMarksAlong() {
        var first = map.open();
        show(PICKUP);
        var second = map.open();
        sync.tick();
        assertTrue(first.isEmpty());
        assertEquals(Map.of("job/pickup", PICKUP), second);
    }

    @Test
    void whatOthersPutThereStays() {
        var world = map.open();
        var home = mark("home", 1, false);
        world.put("home", home);
        show(PICKUP, FAR);
        show(NEAR);
        show();
        sync.giveUp();
        assertEquals(Map.of("home", home), world);
        assertFalse(map.calls.contains("-home"));
    }

    @Test
    void withoutAContractTheMapIsLeftAlone() {
        map.broken = true;
        for (int tick = 0; tick < 5; tick++) show();
        assertEquals(List.of(), map.calls);
    }

    @Test
    void afterAFaultOnlyWhatWasAddedIsTakenBack() {
        var world = map.open();
        show(PICKUP);
        map.broken = true;
        sync.want(List.of(PICKUP, FAR));
        assertThrows(NoSuchMethodError.class, sync::tick);
        map.broken = false;
        assertEquals(0, sync.giveUp());
        assertTrue(world.isEmpty());
        assertEquals(List.of("+job/pickup", "-job/pickup"), map.calls);
    }

    @Test
    void aMarkThatFailedHalfwayIsTakenBackToo() {
        var world = map.open();
        var home = mark("home", 1, false);
        world.put("home", home);
        map.failsAfter = "+job/destination";
        sync.want(List.of(PICKUP, FAR));
        assertThrows(IllegalStateException.class, sync::tick);
        assertEquals(3, world.size());
        assertEquals(0, sync.giveUp());
        assertEquals(Map.of("home", home), world);
    }

    @Test
    void aRemovalThatFailedHalfwayIsTriedAgain() {
        var world = map.open();
        show(PICKUP, FAR);
        map.failsBefore = "-job/pickup";
        sync.want(List.of(NEAR));
        assertThrows(IllegalStateException.class, sync::tick);
        assertEquals(0, sync.giveUp());
        assertTrue(world.isEmpty());
    }

    @Test
    void oneMarkThatCannotBeRemovedKeepsNoOther() {
        var world = map.open();
        show(PICKUP, FAR);
        map.stuck = "job/pickup";
        assertEquals(1, sync.giveUp());
        assertEquals(Map.of("job/pickup", PICKUP), world);
    }

    @Test
    void aFaultWhileLeavingTheOldWorldPutsNothingInTheNewOne() {
        var first = map.open();
        show(PICKUP, FAR);
        var second = map.open();
        map.failsBefore = "-job/destination";
        assertThrows(IllegalStateException.class, sync::tick);
        assertEquals(0, sync.giveUp());
        assertTrue(first.isEmpty());
        assertTrue(second.isEmpty());
    }

    @Test
    void onlyTheVersionTheMarksAreBuiltForIsUsed() {
        assertTrue(XaeroVersion.supported("26.6.0"));
        for (String version : List.of("26.6.1", "26.7.0", "26.6.0-beta", "26.6.0.1", "26.6", "26.5.9", "27.0.0", "126.6.0", "")) assertFalse(XaeroVersion.supported(version), version);
    }

    private void show(ContractMark... marks) {
        sync.want(List.of(marks));
        sync.tick();
    }

    private static ContractMark mark(String id, int x, boolean current) {
        return new ContractMark(id, ContractMark.Role.DESTINATION, current, "minecraft:overworld", x, 64, 0, false, id);
    }

    private static final class FakeMap implements MarkSync.MarkMap<Map<String, ContractMark>> {
        final List<String> calls = new ArrayList<>();
        Map<String, ContractMark> world;
        boolean broken;
        /** Each works once. */
        String failsAfter, failsBefore;
        String stuck;

        Map<String, ContractMark> open() {
            return world = new TreeMap<>();
        }

        @Override
        public Map<String, ContractMark> world() {
            if (broken) throw new NoSuchMethodError("changed");
            return world;
        }

        @Override
        public void add(Map<String, ContractMark> world, ContractMark mark) {
            calls.add("+" + mark.id());
            assertEquals(null, world.put(mark.id(), mark), "put over another mark");
            if (("+" + mark.id()).equals(failsAfter)) {
                failsAfter = null;
                throw new IllegalStateException("after the work");
            }
        }

        @Override
        public void remove(Map<String, ContractMark> world, ContractMark mark) {
            calls.add("-" + mark.id());
            if (mark.id().equals(stuck)) throw new NoSuchMethodError("changed");
            if (("-" + mark.id()).equals(failsBefore)) {
                failsBefore = null;
                throw new IllegalStateException("before the work");
            }
            assertEquals(mark, world.remove(mark.id()), "not ours, or gone already");
        }
    }
}
