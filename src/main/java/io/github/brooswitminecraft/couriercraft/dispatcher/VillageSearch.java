package io.github.brooswitminecraft.couriercraft.dispatcher;

import io.github.brooswitminecraft.couriercraft.CourierCraftMod;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The places that boards ask about, looked at one after the other on a thread of its own, for as long as a server runs.
 *
 * <ul>
 *   <li>It takes a limited number of places at a time and refuses more; a refusal is never an answer.</li>
 *   <li>A place that several ask about is looked at once.</li>
 *   <li>A look that fails is over like any other, but it is no answer: whoever waited is told, and whoever asks later has
 *       the place looked at again. The search never does that by itself.</li>
 *   <li>A place that nobody waits for any more is dropped at once, whether it waits or is being looked at.</li>
 *   <li>{@link #close} ends all of it, so nothing holds on to a stopped server or works for it.</li>
 * </ul>
 */
final class VillageSearch {
    record Place(ResourceKey<Level> dimension, long chunk) {
        Place(Level level, ChunkPos chunk) {
            this(level.dimension(), chunk.toLong());
        }
    }

    /** What is found out about a place, or null when that was cut short. Runs on the search's thread. */
    interface Look {
        VillagePlacementService.Ground at(Question question) throws Exception;
    }

    private static final int REMEMBERED = 4096;

    private final int capacity;
    private final ThreadPoolExecutor worker;
    private final Map<Place, VillagePlacementService.Ground> known = new LinkedHashMap<>(256, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Place, VillagePlacementService.Ground> eldest) {
            return size() > REMEMBERED;
        }
    };
    /** Every place that waits or is being looked at, but not one whose answer won't count any more. */
    private final Map<Place, Question> open = new HashMap<>();
    private long asked;
    private boolean closed;

    /** @param capacity how many places may wait or be looked at together */
    VillageSearch(int capacity) {
        this.capacity = capacity;
        // World generation takes the same look on its own worker threads. One thread here bounds what boards can cost a server.
        worker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity), work -> {
            Thread thread = new Thread(work, "Dynamic Contracts village search");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
        worker.allowCoreThreadTimeOut(true);
    }

    final class Question implements Runnable {
        private final Place place;
        private final Look look;
        private final Set<Object> askers = new HashSet<>();
        private final CompletableFuture<Void> over = new CompletableFuture<>();
        private boolean outdated;
        private volatile boolean failed;

        private Question(Place place, Look look) {
            this.place = place;
            this.look = look;
        }

        /** Done once this place is dealt with. What came of it, if anything, is then {@link VillageSearch#known}. */
        CompletableFuture<Void> over() {
            return over;
        }

        /** Whether the look came to its end without being able to tell. To be asked once this is {@link #over}. */
        boolean failed() {
            return failed;
        }

        /** Whether an answer is still of use to anybody. */
        boolean isWanted() {
            synchronized (VillageSearch.this) {
                return !closed && !outdated && !askers.isEmpty();
            }
        }

        @Override
        public void run() {
            VillagePlacementService.Ground ground = null;
            boolean threw = false;
            try {
                ground = isWanted() ? look.at(this) : null;
            } catch (Exception | LinkageError e) {
                CourierCraftMod.LOGGER.warn("Can't tell whether chunk {} in {} is ocean, so no job leads there for now: {}", new ChunkPos(place.chunk()), place.dimension().location(), e.toString());
                threw = true;
            } finally {
                synchronized (VillageSearch.this) {
                    if (ground != null && !outdated && !closed) {
                        known.put(place, ground);
                    }
                    failed = threw && !outdated && !closed;
                    open.remove(place, this);
                }
                over.complete(null);
            }
        }
    }

    /**
     * Asks about a place on somebody's behalf.
     *
     * @param look only used, and at once, when nobody asked about this place yet
     * @return null when the search has as much as it takes, or has ended: nothing is known then, and asking again later may work
     */
    synchronized Question ask(Object asker, Place place, Supplier<Look> look) {
        if (closed) {
            return null;
        }
        Question question = open.get(place);
        if (question == null) {
            if (open.size() >= capacity) {
                return null;
            }
            question = new Question(place, look.get());
            open.put(place, question);
            asked++;
            worker.execute(question);
        }
        question.askers.add(asker);
        return question;
    }

    /** This asker doesn't wait for the answer any more. With the last one the question goes. */
    void leave(Object asker, Question question) {
        List<Question> gone;
        synchronized (this) {
            question.askers.remove(asker);
            if (!question.askers.isEmpty()) {
                return;
            }
            gone = drop(List.of(question));
        }
        end(gone);
    }

    /** What was found out about a place, or null. */
    synchronized VillagePlacementService.Ground known(Place place) {
        return known.get(place);
    }

    /** Finds out about a place on the caller's own thread, which has to wait for it. */
    VillagePlacementService.Ground now(Place place, Look look) {
        Question question = new Question(place, look);
        question.askers.add(question);
        synchronized (this) {
            asked++;
        }
        question.run();
        return known(place);
    }

    /** Drops what is known about these places, and the questions about them. */
    void forget(Predicate<Place> which) {
        List<Question> gone;
        synchronized (this) {
            known.keySet().removeIf(which);
            gone = drop(open.values().stream().filter(question -> which.test(question.place)).toList());
        }
        end(gone);
    }

    /** Whatever waits leaves the queue; what is being looked at gives no answer any more. */
    private List<Question> drop(List<Question> questions) {
        for (Question question : questions) {
            question.outdated = true;
            take(question);
        }
        return questions;
    }

    /** Tells whoever waits, outside the lock. Whoever still needs the place asks again. */
    private static void end(List<Question> dropped) {
        for (Question question : dropped) {
            question.over.complete(null);
        }
    }

    /** Takes a question out, and out of the queue if it still waits there. */
    private void take(Question question) {
        worker.remove(question);
        open.remove(question.place, question);
    }

    /**
     * Ends the search: nothing more is taken, what waits is dropped, and what is being looked at gets some time to end.
     * It is never interrupted, because it may be waiting for land that a terrain mod is building for the rest of the game.
     *
     * @return whether nothing of it runs any more
     */
    boolean close(long wait, TimeUnit unit) {
        synchronized (this) {
            closed = true;
        }
        forget(place -> true);
        worker.shutdown();
        try {
            return worker.awaitTermination(wait, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** How many places wait or are being looked at. */
    synchronized int size() {
        return open.size();
    }

    /** How many places were taken so far. */
    synchronized long asked() {
        return asked;
    }

    ThreadPoolExecutor worker() {
        return worker;
    }
}
