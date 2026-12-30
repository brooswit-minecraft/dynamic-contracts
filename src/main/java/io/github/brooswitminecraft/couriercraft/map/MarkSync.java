package io.github.brooswitminecraft.couriercraft.map;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps a map's marks the same as the contract's. A map mod comes up some time after the server's message and starts over
 * with another world, so this is asked every tick, and does nothing as long as both are the same.
 *
 * <p>It only ever removes a mark that it added itself, or tried to: a mark counts as shown from before it is added until
 * its removal has worked, so a map that fails halfway through either can still be cleaned up.
 *
 * @param <W> what the map mod keeps one world's marks in; another object means another world
 */
final class MarkSync<W> {
    interface MarkMap<W> {
        /** Null while the map isn't ready. */
        W world();

        void add(W world, ContractMark mark);

        void remove(W world, ContractMark mark);
    }

    private final MarkMap<W> map;
    private final List<ContractMark> shown = new ArrayList<>();
    private List<ContractMark> wanted = List.of();
    private W world;

    MarkSync(MarkMap<W> map) {
        this.map = map;
    }

    void want(List<ContractMark> marks) {
        wanted = List.copyOf(marks);
    }

    void tick() {
        // Without a contract the map mod is left alone.
        if (wanted.isEmpty() && shown.isEmpty()) return;
        W now = map.world();
        if (now != world) {
            removeAll();
            world = now;
        }
        if (now == null) return;
        // Removed first: a changed mark keeps its id.
        for (ContractMark mark : List.copyOf(shown)) if (!wanted.contains(mark)) remove(mark);
        for (ContractMark mark : wanted) {
            if (shown.contains(mark)) continue;
            shown.add(mark);
            map.add(now, mark);
        }
        if (shown.isEmpty()) world = null;
    }

    /** For a map that failed: tries to take back each mark, whatever happens to the others, and says how many are left. */
    int giveUp() {
        wanted = List.of();
        for (ContractMark mark : List.copyOf(shown)) {
            try {
                remove(mark);
            } catch (RuntimeException | LinkageError ignored) {
                // The fault itself is in the log already.
            }
        }
        return shown.size();
    }

    private void removeAll() {
        for (ContractMark mark : List.copyOf(shown)) remove(mark);
    }

    private void remove(ContractMark mark) {
        map.remove(world, mark);
        shown.remove(mark);
    }
}
