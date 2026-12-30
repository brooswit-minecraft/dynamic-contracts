package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Versioned, server-owned data. No command execution or game-specific code in a definition. */
public record ContractDefinition(String id, String title, String description, int minRank,
        int maxRank, int baseReward, double rewardPerBlock, int deadlineTicks,
        double difficulty, Map<String, Selector> selectors, List<Step> steps, ContractScoring scoring, List<Quest.Node> objectives,
        /* selectors whose villagers have to live until the contract is over */ List<String> keepAlive) {
    public ContractDefinition(String id,String title,String description,int minRank,int maxRank,int baseReward,double rewardPerBlock,int deadlineTicks,double difficulty,Map<String,Selector> selectors,List<Step> steps,ContractScoring scoring,List<Quest.Node> objectives){this(id,title,description,minRank,maxRank,baseReward,rewardPerBlock,deadlineTicks,difficulty,selectors,steps,scoring,objectives,List.of());}
    /** A plain list of steps, done one after the other. */
    public ContractDefinition(String id,String title,String description,int minRank,int maxRank,int baseReward,double rewardPerBlock,int deadlineTicks,double difficulty,Map<String,Selector> selectors,List<Step> steps,ContractScoring scoring){this(id,title,description,minRank,maxRank,baseReward,rewardPerBlock,deadlineTicks,difficulty,selectors,steps,scoring,List.of());}
    public ContractDefinition(String id,String title,String description,int minRank,int maxRank,int baseReward,double rewardPerBlock,int deadlineTicks,double difficulty,Map<String,Selector> selectors,List<Step> steps){this(id,title,description,minRank,maxRank,baseReward,rewardPerBlock,deadlineTicks,difficulty,selectors,steps,ContractScoring.DEFAULT);}
    public enum Selection { SOURCE, LOCAL_VILLAGER, NEIGHBOR_VILLAGE, OTHER_VILLAGE, NEARBY, POTENTIAL_SETTLEMENT;
        /** Always one certain villager. The provider may be a board, and the others are only places. */
        boolean villager() { return this == LOCAL_VILLAGER || this == NEIGHBOR_VILLAGE || this == OTHER_VILLAGE; }
    }
    public enum Action { REACH, TAKE_PARCEL, GIVE_PARCEL, SPAWN_ENCOUNTER, DEFEAT_GROUP, RETURN_PROOF,
        RESOURCE_TURN_IN, CHECKPOINT, REWARD, PLACE_POST,
        /** Only among named objectives: once it opens, the contract has failed. */
        FAIL,
        /** Only among named objectives: the villager of the objective's {@code who} walks with the player to the target. */
        ESCORT;
        /** Needs one certain villager, who may only be known once its land is loaded. */
        boolean meets() { return this == TAKE_PARCEL || this == GIVE_PARCEL || this == RETURN_PROOF; }
    }

    public record Selector(Selection kind, int minDistance, int maxDistance, String profession) {
        public Selector {
            Objects.requireNonNull(kind);
            if (minDistance < 0 || maxDistance < minDistance || maxDistance > 20_000)
                throw new IllegalArgumentException("Invalid selector distances");
            profession = profession == null ? "" : profession;
        }
    }

    /** A quantity, item or entity belongs to the step; optional values have explicit defaults. */
    public record Step(Action action, String target, String item, int count, String entity, int radius, String description) {
        public Step {
            Objects.requireNonNull(action); Objects.requireNonNull(target); Objects.requireNonNull(description);
            item = item == null ? "" : item; entity = entity == null ? "" : entity;
            if (radius < 1 || radius > 64 || count < 0 || count > 4096 || description.isBlank() || description.length() > 160)
                throw new IllegalArgumentException("Invalid step bounds");
            if (action == Action.SPAWN_ENCOUNTER && (entity.isBlank() || count < 1 || count > EncounterLayout.MAX_GROUP))
                throw new IllegalArgumentException("Encounter requires 1.." + EncounterLayout.MAX_GROUP + " entities");
            if (action == Action.RESOURCE_TURN_IN && (item.isBlank() || count < 1))
                throw new IllegalArgumentException("Resource turn-in requires an item and count");
        }
    }

    public ContractDefinition {
        Objects.requireNonNull(id); Objects.requireNonNull(title); Objects.requireNonNull(description);
        selectors = Map.copyOf(selectors); steps = List.copyOf(steps); scoring=scoring==null?ContractScoring.DEFAULT:scoring;
        objectives = List.copyOf(objectives); keepAlive = List.copyOf(keepAlive);
        if (title.isBlank() || title.length() > 60 || description.length() > 240 || minRank < 1 || maxRank > 5
                || minRank > maxRank || baseReward < 1 || baseReward > 4096 || !Double.isFinite(rewardPerBlock)
                || rewardPerBlock < 0 || rewardPerBlock > 5 || !Double.isFinite(difficulty) || difficulty < 0 || difficulty > 1
                || deadlineTicks < 200 || deadlineTicks > 2_000_000 || steps.isEmpty() || steps.size() > 32
                || selectors.size() > 32 || steps.getLast().action() != Action.REWARD)
            throw new IllegalArgumentException("Invalid contract " + id);
        for (Step step : steps) if (!selectors.containsKey(step.target()))
            throw new IllegalArgumentException("Unknown selector " + step.target() + " in " + id);
        if (steps.stream().filter(s -> s.action() == Action.SPAWN_ENCOUNTER).count() > (objectives.isEmpty() ? 1 : Quest.MAX_ENCOUNTERS))
            throw new IllegalArgumentException(objectives.isEmpty() ? "Only one encounter group in a plain list of steps" : "More than " + Quest.MAX_ENCOUNTERS + " encounters in one quest");
        if (steps.stream().filter(s -> s.action() == Action.REWARD).count() != 1)
            throw new IllegalArgumentException("One final reward required");
        if (!objectives.isEmpty()) Quest.check(objectives, steps);
        // Plain contracts stay readable for versions that know neither.
        else if (!keepAlive.isEmpty() || steps.stream().anyMatch(s -> s.action() == Action.FAIL || s.action() == Action.ESCORT))
            throw new IllegalArgumentException("Failing, escorts and keep_alive need named objectives");
        List<String> wards = wards(keepAlive, objectives);
        if (Set.copyOf(keepAlive).size() != keepAlive.size() || wards.size() > Quest.MAX_WARDS)
            throw new IllegalArgumentException("Bad list of villagers to keep alive in " + id);
        for (String who : wards) if (!selectors.containsKey(who) || !selectors.get(who).kind().villager())
            throw new IllegalArgumentException("Selector " + who + " in " + id + " doesn't pick a villager to keep alive");
        // A remote ward must be bound by a mandatory meeting on EACH reward-reaching
        // path, including alternatives. Mere presence in an optional branch is insufficient.
        List<Quest.Way> rewardWays = null;
        for (String who : keepAlive) if (selectors.get(who).kind() != Selection.LOCAL_VILLAGER) {
            if (rewardWays == null) rewardWays = Quest.ways(objectives).getLast();
            long meetings = 0;
            for (int n = 0; n < objectives.size(); n++)
                if (objectives.get(n).who().equals(who) || (steps.get(n).action().meets() && steps.get(n).target().equals(who)))
                    meetings |= 1L << n;
            if (meetings == 0) throw new IllegalArgumentException("Nobody ever meets " + who + ", so nobody can keep them alive");
            final long requiredMeetings = meetings;
            if (rewardWays.stream().anyMatch(way -> (way.done() & requiredMeetings) == 0))
                throw new IllegalArgumentException("A reward path never meets " + who + ", so nobody can keep them alive");
        }
        for (int n = 0; n < objectives.size(); n++) if (objectives.get(n).who().equals(steps.get(n).target()))
            throw new IllegalArgumentException("Objective " + objectives.get(n).name() + " leads somebody to themselves");
    }
    /** The selectors of everybody whose death ends the contract, now or at some point of it. */
    List<String> wards() { return wards(keepAlive, objectives); }
    private static List<String> wards(List<String> keepAlive, List<Quest.Node> objectives) {
        Set<String> found = new LinkedHashSet<>(keepAlive);
        for (Quest.Node node : objectives) if (!node.who().isEmpty()) found.add(node.who());
        return List.copyOf(found);
    }
    public boolean available(int rank) { return rank >= minRank && rank <= maxRank; }
}
