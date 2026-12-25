package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.*;

/** Completed runs are immutable; every instance gets one score. Best run per player per definition ranks on the board. */
public final class ContractJournal {
    public record ScoreEntry(UUID instance,UUID player,String playerName,String definition,int score,long completedTick,long elapsedTicks){
        public ScoreEntry {Objects.requireNonNull(instance);Objects.requireNonNull(player);Objects.requireNonNull(definition);Objects.requireNonNull(playerName);if(score<1||elapsedTicks<0||playerName.isBlank()||playerName.length()>64)throw new IllegalArgumentException("Bad score entry");}
    }
    private static final Comparator<ScoreEntry> ORDER=Comparator.comparingInt(ScoreEntry::score).reversed().thenComparingLong(ScoreEntry::completedTick).thenComparing(s->s.player().toString()).thenComparing(s->s.instance().toString());
    private final Map<UUID,ContractInstance> active = new HashMap<>();
    private final Map<UUID,List<ContractInstance>> completed = new HashMap<>();
    private final Map<UUID,ScoreEntry> scores=new HashMap<>();
    public Optional<ContractInstance> active(UUID player){return Optional.ofNullable(active.get(player));}
    public boolean accept(ContractInstance i){return !i.complete()&&!scores.containsKey(i.id())&&active.putIfAbsent(i.player(),i)==null;}
    public boolean replace(ContractInstance expected,ContractInstance next){return replace(expected,next,next.deadlineTick(),next.player().toString());}
    public boolean replace(ContractInstance expected,ContractInstance next,long now,String name){
        if(!expected.id().equals(next.id())||!expected.player().equals(next.player())||!expected.steps().equals(next.steps())||
                next.cursor()<expected.cursor()||next.cursor()>expected.cursor()+1||!expected.scoring().equals(next.scoring())||expected.acceptedRank()!=next.acceptedRank()||!Objects.equals(expected.plannedDistance(),next.plannedDistance())||
                (next.complete()&&(now<next.acceptedTick()||now>next.deadlineTick()||scores.containsKey(next.id())))||!active.replace(expected.player(),expected,next))return false;
        if(next.complete()){
            active.remove(next.player(),next);
            completed.computeIfAbsent(next.player(),p->new ArrayList<>()).add(next);
            scores.put(next.id(),entry(next,now,name));
        }
        return true;
    }
    private static ScoreEntry entry(ContractInstance i,long now,String name){return new ScoreEntry(i.id(),i.player(),name,i.definition(),i.scoring().score(i,now),now,now-i.acceptedTick());}
    public Optional<ScoreEntry> scoreFor(UUID id){return Optional.ofNullable(scores.get(id));}
    public List<ScoreEntry> allScores(){return List.copyOf(scores.values());}
    public List<ScoreEntry> leaderboard(String definition,int limit){
        if(limit<1||limit>100)throw new IllegalArgumentException("Invalid board size");
        Map<UUID,ScoreEntry> best=new HashMap<>();
        for(var row:scores.values())if(row.definition().equals(definition))best.merge(row.player(),row,(a,b)->ORDER.compare(a,b)<=0?a:b);
        return best.values().stream().sorted(ORDER).limit(limit).toList();
    }
    public boolean bind(ContractInstance expected,ContractInstance next){
        if(expected.complete()||next.complete()||expected.cursor()!=next.cursor())return false;
        var target=next.current().target();if(target.participant()==null)return false;
        try {if(!expected.bindCurrent(target.participant(),target.x(),target.y(),target.z()).equals(next))return false;}catch(IllegalStateException invalid){return false;}
        return active.replace(expected.player(),expected,next);
    }
    public Optional<ContractInstance> nearer(ContractInstance expected,int blocks){
        var next=expected.nearer(blocks);return !next.equals(expected)&&active.replace(expected.player(),expected,next)?Optional.of(next):Optional.empty();
    }
    public boolean expire(ContractInstance i){return active.remove(i.player(),i);}
    public int rank(UUID player){return Math.min(5,1+completed(player).size()/3);}
    public List<ContractInstance> completed(UUID player){return List.copyOf(completed.getOrDefault(player,List.of()));}
    public List<ContractInstance> allActive(){return List.copyOf(active.values());}
    public List<ContractInstance> allCompleted(){return completed.values().stream().flatMap(List::stream).toList();}
    public void restore(List<ContractInstance> active,List<ContractInstance> completed){restore(active,completed,List.of(),true);}
    public void restore(List<ContractInstance> active,List<ContractInstance> completed,List<ScoreEntry> saved,boolean migrate){
        this.active.clear();this.completed.clear();scores.clear();Set<UUID> ids=new HashSet<>();Map<UUID,ContractInstance> finished=new HashMap<>();
        for(var i:active)if(!ids.add(i.id())||!accept(i))throw new IllegalArgumentException("Duplicate or completed active contract");
        for(var i:completed){if(!i.complete()||!ids.add(i.id()))throw new IllegalArgumentException("Bad completed contract");this.completed.computeIfAbsent(i.player(),p->new ArrayList<>()).add(i);finished.put(i.id(),i);}
        for(var s:saved){var i=finished.get(s.instance());if(i==null||!i.player().equals(s.player())||!i.definition().equals(s.definition())||s.completedTick()<i.acceptedTick()||s.completedTick()>i.deadlineTick()||s.elapsedTicks()!=s.completedTick()-i.acceptedTick()||s.score()!=i.scoring().score(i,s.completedTick())||scores.putIfAbsent(s.instance(),s)!=null)throw new IllegalArgumentException("Invalid score history");}
        for(var i:finished.values())if(!scores.containsKey(i.id())){if(!migrate)throw new IllegalArgumentException("Missing completed score");scores.put(i.id(),entry(i,i.deadlineTick(),i.player().toString()));}
    }
}
