package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.*;

import static io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;

/**
 * The named objectives of an accepted quest and how far each one is.
 *
 * <p>Objectives are written in an order in which each one refers only to earlier ones, so they can't wait for each other
 * in a circle, and one pass from first to last settles all of them. The last one is the reward. What is done, failed or
 * closed never changes again. So the marks alone say where a quest stands, and nothing has to be replayed after a restart.
 *
 * <p>A contract that is a plain list of steps has no quest; it goes on by {@link ContractInstance#cursor()} as always.
 */
public record Quest(List<Node> nodes, List<Mark> marks, List<Ward> wards) {
    public Quest(List<Node> nodes, List<Mark> marks) { this(nodes, marks, List.of()); }
    /** More ways through one quest than this are a mistake in the data, or more than anybody could test. */
    static final int MAX_WAYS = 512;
    /** Each brings a group of its own. */
    static final int MAX_ENCOUNTERS = 8;
    static final int MAX_WARDS = 8;

    public enum State {
        WAITING, OPEN, DONE, FAILED,
        /** Can't be opened any more, or another objective of its choice was taken. */
        CLOSED;
        public boolean settled() { return this == DONE || this == FAILED || this == CLOSED; }
    }

    /** @param since the server's game time at which the objective came into this state */
    public record Mark(State state, long since) {
        public Mark { Objects.requireNonNull(state); }
    }

    /**
     * What has to be settled before an objective opens, and what belongs to it.
     *
     * @param all        every one of these is done
     * @param any        at least one of these is done, if any is named
     * @param failed     every one of these has failed
     * @param choice     finishing one objective closes the others with the same choice; empty for none
     * @param limitTicks an open objective fails after this time; 0 for never
     * @param of         the objective that gave out what this one takes back; empty for none
     * @param who        the selector whose villager an escort leads; empty for every other objective
     * @param height     how far above or below its destination an escort may still arrive; 0 for every other objective
     */
    public record Node(String name, List<String> all, List<String> any, List<String> failed, String choice, int limitTicks, String of, String who, int height) {
        /** What an escort's file says by saying nothing: a slope or a step, but not the next cave. */
        public static final int HEIGHT = 8;
        public Node(String name, List<String> all, List<String> any, List<String> failed, String choice, int limitTicks, String of, String who) { this(name, all, any, failed, choice, limitTicks, of, who, 0); }
        public Node(String name, List<String> all, List<String> any, List<String> failed, String choice, int limitTicks, String of) { this(name, all, any, failed, choice, limitTicks, of, ""); }
        public Node {
            Objects.requireNonNull(name);
            all = all == null ? List.of() : List.copyOf(all);
            any = any == null ? List.of() : List.copyOf(any);
            failed = failed == null ? List.of() : List.copyOf(failed);
            choice = choice == null ? "" : choice;
            of = of == null ? "" : of;
            who = who == null ? "" : who;
            if (!name.matches("[a-z0-9_]{1,32}")) throw new IllegalArgumentException("Bad objective name " + name);
            if (!choice.matches("[a-z0-9_]{0,32}")) throw new IllegalArgumentException("Bad choice name " + choice);
            if (limitTicks < 0 || limitTicks > 0 && limitTicks < 20 || limitTicks > 2_000_000)
                throw new IllegalArgumentException("Bad time limit of " + name);
            // Also what a quest saved before there was a height reads as.
            if (height == 0 && !who.isEmpty()) height = HEIGHT;
            if (height < 0 || height > 64 || height > 0 && who.isEmpty()) throw new IllegalArgumentException("Bad height of " + name);
        }
        public boolean canFail() { return limitTicks > 0; }
        /** Every objective this one waits for. */
        List<String> refers() {
            List<String> names = new ArrayList<>(all);
            names.addAll(any);
            names.addAll(failed);
            return names;
        }
    }

    /** What a villager of the contract is doing. */
    public enum Walk {
        /** What it likes. */
        OWN,
        /** Walking after the player. */
        FOLLOWS,
        /** Standing, because the player is too far ahead. Goes on by itself. */
        BEHIND,
        /** Standing, because the player said so. */
        WAITS
    }
    /** How a villager was lost. Only a death is a failure; one that is simply not there any more is nobody's fault. */
    public enum Loss { DEAD, GONE }

    /**
     * One villager whose life the contract depends on: the same one from the moment it is known to the end.
     *
     * @param who          the selector that picked it
     * @param kept         it has to live until the contract is over, not only until it is brought somewhere
     * @param at           who it is, once that is known, and where it was last seen
     * @param missingSince since when it hasn't been where it was last seen, although that land is loaded; 0 if it isn't missed
     * @param loss         null as long as it isn't lost
     */
    public record Ward(String who, boolean kept, ContractInstance.Target at, Walk walk, long missingSince, Loss loss) {
        public Ward {
            Objects.requireNonNull(who);
            Objects.requireNonNull(at);
            walk = walk == null ? Walk.OWN : walk;
            if (at.participant() == null && (walk != Walk.OWN || missingSince != 0 || loss != null)) throw new IllegalArgumentException("Nobody known as " + who + " yet");
        }
        static Ward of(String who, boolean kept, ContractInstance.Target at) { return new Ward(who, kept, at, Walk.OWN, 0, null); }
        public UUID person() { return at.participant(); }
        /** Found there, so it isn't missed. */
        Ward seen(ContractInstance.Target at) { return new Ward(who, kept, at, walk, 0, loss); }
        Ward walk(Walk walk) { return new Ward(who, kept, at, walk, missingSince, loss); }
        Ward missing(long since) { return new Ward(who, kept, at, walk, since, loss); }
        Ward lost(Loss loss) { return new Ward(who, kept, at, walk, missingSince, loss); }
    }

    public Quest {
        nodes = List.copyOf(nodes);
        marks = List.copyOf(marks);
        wards = wards == null ? List.of() : List.copyOf(wards);
        check(nodes);
        Set<String> known = new HashSet<>(), led = new HashSet<>();
        for (Ward ward : wards) if (!known.add(ward.who())) throw new IllegalArgumentException("Two villagers known as " + ward.who());
        for (Node node : nodes) if (!node.who().isEmpty()) led.add(node.who());
        if (!known.containsAll(led) || wards.size() > MAX_WARDS || wards.stream().anyMatch(ward -> !ward.kept() && !led.contains(ward.who())))
            throw new IllegalArgumentException("The villagers of a quest don't match its objectives");
        if (marks.size() != nodes.size()) throw new IllegalArgumentException("Every objective needs one state");
        for (int n = 0; n < nodes.size(); n++) {
            State state = marks.get(n).state();
            boolean opened = state == State.OPEN || state == State.DONE || state == State.FAILED;
            if (opened && !ready(nodes, marks, nodes.get(n)) || state == State.FAILED && !nodes.get(n).canFail())
                throw new IllegalArgumentException("Objective " + nodes.get(n).name() + " can't be " + state);
            if (state == State.DONE) for (int other : rivals(nodes, n))
                if (!marks.get(other).state().settled() || marks.get(other).state() == State.DONE)
                    throw new IllegalArgumentException("Two ways taken at choice " + nodes.get(n).choice());
        }
        if (!settle(nodes, marks, 0).equals(marks)) throw new IllegalArgumentException("An objective that should have opened or closed is still waiting");
    }

    public static Quest start(List<Node> nodes, long now) { return start(nodes, List.of(), now); }
    public static Quest start(List<Node> nodes, List<Ward> wards, long now) {
        return new Quest(nodes, settle(nodes, Collections.nCopies(nodes.size(), new Mark(State.WAITING, now)), now), wards);
    }

    public State state(int n) { return marks.get(n).state(); }
    /** Everything the player can work on now, in the order of the data. */
    public List<Integer> open() {
        List<Integer> found = new ArrayList<>();
        for (int n = 0; n < marks.size(); n++) if (state(n) == State.OPEN) found.add(n);
        return List.copyOf(found);
    }
    public boolean complete() { return marks.getLast().state() == State.DONE; }
    /** The reward can't be reached any more. */
    public boolean lost() { return marks.getLast().state() == State.FAILED || marks.getLast().state() == State.CLOSED; }
    /** The step shown first: the earliest open one, or the end of the list once all is done. */
    int cursor() {
        if (complete()) return nodes.size();
        List<Integer> open = open();
        return open.isEmpty() ? 0 : open.getFirst();
    }
    public boolean late(int n, long now) {
        return state(n) == State.OPEN && nodes.get(n).limitTicks() > 0 && now > marks.get(n).since() + nodes.get(n).limitTicks();
    }
    /** A ward explicitly kept alive must be identified and not lost before any reward. */
    boolean keptReadyForReward() {
        return wards.stream().filter(Ward::kept).allMatch(ward -> ward.person() != null && ward.loss() == null);
    }
    public Quest finish(int n, long now) {
        if (n == nodes.size() - 1 && !keptReadyForReward())
            throw new IllegalStateException("The reward requires every kept villager to be known and safe");
        List<Mark> next = settled(n, State.DONE, now);
        for (int other : rivals(nodes, n)) if (!next.get(other).state().settled()) next.set(other, new Mark(State.CLOSED, now));
        return then(next, now);
    }
    public Quest fail(int n, long now) {
        if (!nodes.get(n).canFail()) throw new IllegalStateException("Objective " + nodes.get(n).name() + " can't fail");
        return then(settled(n, State.FAILED, now), now);
    }
    /** Nobody is led on when no open objective asks for it any more. */
    private Quest then(List<Mark> next, long now) {
        List<Mark> settled = settle(nodes, next, now);
        List<Ward> free = new ArrayList<>(wards);
        free.replaceAll(ward -> ward.walk() == Walk.OWN || led(settled, ward, State.OPEN::equals) ? ward : ward.walk(Walk.OWN));
        return new Quest(nodes, settled, free);
    }
    private boolean led(List<Mark> marks, Ward ward, java.util.function.Predicate<State> state) {
        for (int n = 0; n < nodes.size(); n++) if (nodes.get(n).who().equals(ward.who()) && state.test(marks.get(n).state())) return true;
        return false;
    }
    /** The villager that an escort leads, or -1. */
    public int ward(int n) {
        for (int w = 0; w < wards.size(); w++) if (wards.get(w).who().equals(nodes.get(n).who())) return w;
        return -1;
    }
    /** Whether the contract still depends on this villager's life: to its end if it is kept, or else until its escorts are settled. */
    public boolean matters(int w) { return !complete() && (wards.get(w).kept() || led(marks, wards.get(w), state -> !state.settled())); }
    /** How somebody the contract depends on was lost, or null. */
    Loss loss() { return wards.stream().map(Ward::loss).filter(Objects::nonNull).findFirst().orElse(null); }
    Quest with(int w, Ward ward) {
        Ward was = wards.get(w);
        if (!was.who().equals(ward.who()) || was.kept() != ward.kept() || was.person() != null && !was.person().equals(ward.person()))
            throw new IllegalStateException("Nobody takes the place of " + was.who());
        if (ward.walk() != Walk.OWN && !led(marks, ward, State.OPEN::equals) || ward.loss() != null && !matters(w)) throw new IllegalStateException("Nobody has to look after " + was.who() + " now");
        List<Ward> next = new ArrayList<>(wards);
        next.set(w, ward);
        return new Quest(nodes, marks, next);
    }
    private List<Mark> settled(int n, State state, long now) {
        if (state(n) != State.OPEN) throw new IllegalStateException("Objective " + nodes.get(n).name() + " isn't open");
        List<Mark> next = new ArrayList<>(marks);
        next.set(n, new Mark(state, now));
        return next;
    }

    /** Whether the other quest is this one or this one a single settled objective later. */
    boolean leadsTo(Quest next) {
        if (equals(next)) return true;
        for (int n : open()) {
            Mark to = next.marks().size() == marks.size() ? next.marks().get(n) : null;
            if (to == null) return false;
            if (to.state() == State.DONE && finish(n, to.since()).equals(next)) return true;
            if (to.state() == State.FAILED && nodes.get(n).canFail() && fail(n, to.since()).equals(next)) return true;
        }
        if (next.wards().size() == wards.size()) for (int w = 0; w < wards.size(); w++) {
            Loss loss = next.wards().get(w).loss();
            if (loss != null && wards.get(w).loss() == null && wards.get(w).person() != null && matters(w) && with(w, wards.get(w).lost(loss)).equals(next)) return true;
        }
        return false;
    }

    private static int index(List<Node> nodes, String name) {
        for (int n = 0; n < nodes.size(); n++) if (nodes.get(n).name().equals(name)) return n;
        return -1;
    }
    private static List<Integer> rivals(List<Node> nodes, int n) {
        List<Integer> found = new ArrayList<>();
        String choice = nodes.get(n).choice();
        if (!choice.isEmpty()) for (int other = 0; other < nodes.size(); other++) if (other != n && nodes.get(other).choice().equals(choice)) found.add(other);
        return found;
    }
    private static boolean ready(List<Node> nodes, List<Mark> marks, Node node) {
        return node.all().stream().allMatch(name -> state(nodes, marks, name) == State.DONE)
                && (node.any().isEmpty() || node.any().stream().anyMatch(name -> state(nodes, marks, name) == State.DONE))
                && node.failed().stream().allMatch(name -> state(nodes, marks, name) == State.FAILED);
    }
    private static boolean impossible(List<Node> nodes, List<Mark> marks, Node node) {
        return node.all().stream().anyMatch(name -> gone(state(nodes, marks, name)))
                || !node.any().isEmpty() && node.any().stream().allMatch(name -> gone(state(nodes, marks, name)))
                || node.failed().stream().map(name -> state(nodes, marks, name)).anyMatch(state -> state == State.DONE || state == State.CLOSED);
    }
    private static boolean gone(State state) { return state == State.FAILED || state == State.CLOSED; }
    private static State state(List<Node> nodes, List<Mark> marks, String name) { return marks.get(index(nodes, name)).state(); }

    /** Opens what may open and closes what never can. One pass is enough, because objectives refer only to earlier ones. */
    private static List<Mark> settle(List<Node> nodes, List<Mark> marks, long now) {
        List<Mark> next = new ArrayList<>(marks);
        for (int n = 0; n < nodes.size(); n++) {
            if (next.get(n).state() != State.WAITING) continue;
            if (impossible(nodes, next, nodes.get(n))) next.set(n, new Mark(State.CLOSED, now));
            else if (ready(nodes, next, nodes.get(n))) next.set(n, new Mark(State.OPEN, now));
        }
        return next;
    }

    private static void check(List<Node> nodes) {
        if (nodes.isEmpty() || nodes.size() > 32) throw new IllegalArgumentException("A quest has 1..32 objectives");
        Set<String> earlier = new HashSet<>();
        for (Node node : nodes) {
            List<String> refers = node.refers();
            for (String name : refers) if (!earlier.contains(name))
                throw new IllegalArgumentException("Objective " + node.name() + " refers to " + name + ", which isn't an earlier objective");
            if (!node.of().isEmpty() && !earlier.contains(node.of()))
                throw new IllegalArgumentException("Objective " + node.name() + " belongs to " + node.of() + ", which isn't an earlier objective");
            if (new HashSet<>(refers).size() != refers.size()) throw new IllegalArgumentException("Objective " + node.name() + " names another one twice");
            for (String name : node.failed()) if (!nodes.get(index(nodes, name)).canFail())
                throw new IllegalArgumentException("Objective " + node.name() + " waits for " + name + " to fail, which has no way to fail");
            if (!earlier.add(node.name())) throw new IllegalArgumentException("Two objectives are named " + node.name());
        }
    }

    /** The objectives, as bits, that are done and that failed on one way through a quest. */
    record Way(long done, long failed) {
        boolean did(int n) { return (done >> n & 1) != 0; }
    }

    /**
     * Every way in which each objective can come to be open. Data is refused if it holds an objective that never can, and
     * the pay goes by the shortest way to the reward.
     */
    static List<List<Way>> ways(List<Node> nodes) {
        check(nodes);
        List<List<Way>> opened = new ArrayList<>(), done = new ArrayList<>(), failed = new ArrayList<>();
        for (int n = 0; n < nodes.size(); n++) {
            Node node = nodes.get(n);
            List<Way> ways = List.of(new Way(0, 0));
            for (String name : node.all()) ways = both(nodes, ways, done.get(index(nodes, name)));
            if (!node.any().isEmpty()) ways = both(nodes, ways, node.any().stream().flatMap(name -> done.get(index(nodes, name)).stream()).distinct().toList());
            for (String name : node.failed()) ways = both(nodes, ways, failed.get(index(nodes, name)));
            List<Integer> rivals = rivals(nodes, n);
            ways = ways.stream().filter(way -> rivals.stream().noneMatch(way::did)).toList();
            if (ways.isEmpty()) throw new IllegalArgumentException("Objective " + node.name() + " can never open");
            long bit = 1L << n;
            opened.add(ways);
            done.add(ways.stream().map(way -> new Way(way.done() | bit, way.failed())).toList());
            failed.add(node.canFail() ? ways.stream().map(way -> new Way(way.done(), way.failed() | bit)).toList() : List.of());
        }
        return List.copyOf(opened);
    }
    private static List<Way> both(List<Node> nodes, List<Way> some, List<Way> others) {
        Set<Way> found = new LinkedHashSet<>();
        for (Way a : some) for (Way b : others) {
            Way way = new Way(a.done() | b.done(), a.failed() | b.failed());
            if ((way.done() & way.failed()) != 0 || twice(nodes, way)) continue;
            found.add(way);
            if (found.size() > MAX_WAYS) throw new IllegalArgumentException("More than " + MAX_WAYS + " ways through one quest");
        }
        return List.copyOf(found);
    }
    private static boolean twice(List<Node> nodes, Way way) {
        Set<String> taken = new HashSet<>();
        for (int n = 0; n < nodes.size(); n++) if (way.did(n) && !nodes.get(n).choice().isEmpty() && !taken.add(nodes.get(n).choice())) return true;
        return false;
    }

    /** What named objectives must keep to beyond a plain list of steps, so that no accepted quest can get stuck. */
    static void check(List<Node> nodes, List<ContractDefinition.Step> steps) {
        if (nodes.size() != steps.size()) throw new IllegalArgumentException("Every step of a quest needs a name");
        List<List<Way>> ways = ways(nodes);
        for (int n = 0; n < nodes.size(); n++) {
            Node node = nodes.get(n);
            Action action = steps.get(n).action();
            for (String name : node.refers()) {
                Action before = steps.get(index(nodes, name)).action();
                if (before == Action.REWARD || before == Action.FAIL) throw new IllegalArgumentException("Nothing comes after the end " + name);
            }
            // Nothing makes up for a villager who was entrusted to the player.
            for (String name : node.failed()) if (steps.get(index(nodes, name)).action() == Action.ESCORT)
                throw new IllegalArgumentException("Objective " + node.name() + " can't make up for the escort " + name);
            if ((action == Action.ESCORT) == node.who().isEmpty())
                throw new IllegalArgumentException("Objective " + node.name() + (action == Action.ESCORT ? " must name in who whom to lead" : " leads nobody"));
            if (action == Action.REWARD || action == Action.FAIL) {
                if (node.refers().isEmpty()) throw new IllegalArgumentException("The end " + node.name() + " must wait for something");
                if (!node.choice().isEmpty() || node.canFail()) throw new IllegalArgumentException("The end " + node.name() + " can't have a choice or a time limit");
            }
            if (!node.choice().isEmpty() && rivals(nodes, n).isEmpty()) throw new IllegalArgumentException("Choice " + node.choice() + " has only one objective");
            if (action == Action.GIVE_PARCEL) {
                int from = index(nodes, node.of());
                if (from < 0 || steps.get(from).action() != Action.TAKE_PARCEL) throw new IllegalArgumentException("Objective " + node.name() + " must name the take_parcel objective it belongs to");
                always(nodes, ways, n, from);
                once(nodes, steps, n);
            } else if (action == Action.DEFEAT_GROUP || action == Action.RETURN_PROOF) {
                int group = source(nodes, steps, n);
                if (group < 0 || group > n) throw new IllegalArgumentException("Objective " + node.name() + (node.of().isEmpty() && steps.stream().filter(s -> s.action() == Action.SPAWN_ENCOUNTER).count() > 1
                        ? " must name the spawn_encounter objective it belongs to" : " has no encounter before it"));
                always(nodes, ways, n, group);
                if (action == Action.RETURN_PROOF) once(nodes, steps, n);
            } else if (!node.of().isEmpty()) throw new IllegalArgumentException("Objective " + node.name() + " belongs to nothing");
        }
    }
    /** Where the parcel, group or proof of an objective comes from, or -1. A quest with one encounter need not name it. */
    static int source(List<Node> nodes, List<ContractDefinition.Step> steps, int n) {
        Action action = steps.get(n).action();
        if (action == Action.SPAWN_ENCOUNTER) return n;
        if (action != Action.DEFEAT_GROUP && action != Action.RETURN_PROOF) return nodes.get(n).of().isEmpty() ? -1 : index(nodes, nodes.get(n).of());
        int only = -1;
        if (!nodes.get(n).of().isEmpty()) only = index(nodes, nodes.get(n).of());
        else for (int at = 0; at < steps.size(); at++) if (steps.get(at).action() == Action.SPAWN_ENCOUNTER) {
            if (only >= 0) return -1;
            only = at;
        }
        return only >= 0 && steps.get(only).action() == Action.SPAWN_ENCOUNTER ? only : -1;
    }
    /** One parcel or proof can't be handed over twice, unless only one of the two ever is. */
    private static void once(List<Node> nodes, List<ContractDefinition.Step> steps, int n) {
        for (int other = 0; other < n; other++)
            if (steps.get(other).action() == steps.get(n).action() && source(nodes, steps, other) == source(nodes, steps, n) && !rivals(nodes, n).contains(other))
                throw new IllegalArgumentException("Objectives " + nodes.get(other).name() + " and " + nodes.get(n).name() + " need the same item, so they must be one choice");
    }
    private static void always(List<Node> nodes, List<List<Way>> ways, int n, int first) {
        if (!ways.get(n).stream().allMatch(way -> way.did(first)))
            throw new IllegalArgumentException("Objective " + nodes.get(n).name() + " can open before " + nodes.get(first).name() + " is done");
    }
}
