package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Versioned, server-owned data. No command execution or game-specific code in a definition. */
public record ContractDefinition(String id, String title, String description, int minRank,
        int maxRank, int baseReward, double rewardPerBlock, int deadlineTicks,
        double difficulty, Map<String, Selector> selectors, List<Step> steps, ContractScoring scoring) {
    public ContractDefinition(String id,String title,String description,int minRank,int maxRank,int baseReward,double rewardPerBlock,int deadlineTicks,double difficulty,Map<String,Selector> selectors,List<Step> steps){this(id,title,description,minRank,maxRank,baseReward,rewardPerBlock,deadlineTicks,difficulty,selectors,steps,ContractScoring.DEFAULT);}
    public enum Selection { SOURCE, LOCAL_VILLAGER, NEIGHBOR_VILLAGE, OTHER_VILLAGE, NEARBY, POTENTIAL_SETTLEMENT }
    public enum Action { REACH, TAKE_PARCEL, GIVE_PARCEL, SPAWN_ENCOUNTER, DEFEAT_GROUP, RETURN_PROOF,
        RESOURCE_TURN_IN, CHECKPOINT, REWARD, PLACE_POST }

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
        if (title.isBlank() || title.length() > 60 || description.length() > 240 || minRank < 1 || maxRank > 5
                || minRank > maxRank || baseReward < 1 || baseReward > 4096 || !Double.isFinite(rewardPerBlock)
                || rewardPerBlock < 0 || rewardPerBlock > 5 || !Double.isFinite(difficulty) || difficulty < 0 || difficulty > 1
                || deadlineTicks < 200 || deadlineTicks > 2_000_000 || steps.isEmpty() || steps.size() > 32
                || selectors.size() > 32 || steps.getLast().action() != Action.REWARD)
            throw new IllegalArgumentException("Invalid contract " + id);
        for (Step step : steps) if (!selectors.containsKey(step.target()))
            throw new IllegalArgumentException("Unknown selector " + step.target() + " in " + id);
        if (steps.stream().filter(s -> s.action() == Action.SPAWN_ENCOUNTER).count() > 1)
            throw new IllegalArgumentException("Only one encounter group per contract");
        if (steps.stream().filter(s -> s.action() == Action.REWARD).count() != 1)
            throw new IllegalArgumentException("One final reward required");
    }
    public boolean available(int rank) { return rank >= minRank && rank <= maxRank; }
}
