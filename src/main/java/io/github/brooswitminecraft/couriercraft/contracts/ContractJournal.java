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
    /** Quests of players who took another contract in an older version, which knows no quests. Each goes on when the other one has ended. */
    private final Map<UUID,ContractInstance> aside=new HashMap<>();
    private final Map<UUID,List<String>> news=new HashMap<>();
    public Optional<ContractInstance> active(UUID player){return Optional.ofNullable(active.get(player));}
    /** One contract at a time; a quest put aside counts too. */
    public boolean hasActive(UUID player){return active.containsKey(player)||aside.containsKey(player);}
    public boolean accept(ContractInstance i){return !i.complete()&&!i.failed()&&!scores.containsKey(i.id())&&!hasActive(i.player())&&active.putIfAbsent(i.player(),i)==null;}
    public boolean replace(ContractInstance expected,ContractInstance next){return replace(expected,next,next.deadlineTick(),next.player().toString());}
    public boolean replace(ContractInstance expected,ContractInstance next,long now,String name){
        if(!expected.id().equals(next.id())||!expected.player().equals(next.player())||!expected.steps().equals(next.steps())||
                next.failed()||!expected.leadsTo(next)||!expected.scoring().equals(next.scoring())||expected.acceptedRank()!=next.acceptedRank()||!Objects.equals(expected.plannedDistance(),next.plannedDistance())||
                (next.complete()&&(now<next.acceptedTick()||now>next.deadlineTick()||scores.containsKey(next.id())))||!swap(expected,next))return false;
        if(next.complete()){
            active.remove(next.player(),next);
            completed.computeIfAbsent(next.player(),p->new ArrayList<>()).add(next);
            scores.put(next.id(),entry(next,now,name));
        }
        return true;
    }
    private boolean swap(ContractInstance expected,ContractInstance next){return active.replace(expected.player(),expected,next)||!next.complete()&&aside.replace(expected.player(),expected,next);}
    /** Takes up a quest that was put aside, once the player has no other contract. */
    public Optional<ContractInstance> resume(UUID player){
        var i=active.containsKey(player)?null:aside.remove(player);if(i!=null)active.put(player,i);return Optional.ofNullable(i);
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
        if(expected.steps().size()!=next.steps().size())return false;
        for(int n:expected.open()){
            var target=next.steps().get(n).target();
            if(expected.steps().get(n).target().participant()!=null||target.participant()==null||!expected.steps().get(n).step().action().meets())continue;
            if(expected.bind(n,target.participant(),target.x(),target.y(),target.z()).equals(next))return active.replace(expected.player(),expected,next);
        }
        if(expected.quest()!=null&&next.quest()!=null)for(int n:expected.open()){
            int w=expected.quest().ward(n);if(w<0||expected.quest().wards().get(w).person()!=null||next.quest().ward(n)!=w)continue;
            var at=next.quest().wards().get(w).at();
            if(at.participant()!=null&&expected.meet(n,at.participant(),at.x(),at.y(),at.z()).equals(next))return active.replace(expected.player(),expected,next);
        }
        return false;
    }
    /** Where the contract's villagers are and whether they walk along; never who they are. */
    public boolean follow(ContractInstance expected,ContractInstance next){return !next.failed()&&expected.sameWalk(next)&&swap(expected,next);}
    /** What happened to a contract while its player was away. */
    public void tell(UUID player,String news){this.news.computeIfAbsent(player,p->new ArrayList<>()).add(news);}
    /** Each is told once. */
    public List<String> told(UUID player){var all=news.remove(player);return all==null?List.of():List.copyOf(all);}
    public Map<UUID,List<String>> allNews(){return Map.copyOf(news);}
    /** The contract can't be fulfilled any more: it ends without pay, score or a try left. Also one that was put aside, or whose player is away. */
    public boolean fail(ContractInstance expected,ContractInstance next){
        return next.failed()&&expected.id().equals(next.id())&&expected.player().equals(next.player())&&expected.steps().equals(next.steps())&&expected.leadsTo(next)&&(active.remove(expected.player(),expected)||aside.remove(expected.player(),expected));
    }
    public Optional<ContractInstance> nearer(ContractInstance expected,int blocks){return nearer(expected,expected.cursor(),blocks);}
    public Optional<ContractInstance> nearer(ContractInstance expected,int n,int blocks){
        var next=expected.nearer(n,blocks);return !next.equals(expected)&&active.replace(expected.player(),expected,next)?Optional.of(next):Optional.empty();
    }
    public boolean expire(ContractInstance i){return active.remove(i.player(),i);}
    public int rank(UUID player){return Math.min(5,1+completed(player).size()/3);}
    public List<ContractInstance> completed(UUID player){return List.copyOf(completed.getOrDefault(player,List.of()));}
    /** Those put aside too. */
    public List<ContractInstance> allActive(){var all=new ArrayList<>(active.values());all.addAll(aside.values());return List.copyOf(all);}
    public List<ContractInstance> allCompleted(){return completed.values().stream().flatMap(List::stream).toList();}
    public boolean hasQuests(){return allActive().stream().anyMatch(i->i.quest()!=null)||!news.isEmpty()||allCompleted().stream().anyMatch(i->i.quest()!=null);}
    /** Only the quests, or only the plain contracts, each with their scores. */
    public ContractJournal part(boolean quests){
        var part=new ContractJournal();
        for(var i:allActive())if(i.quest()!=null==quests)part.active.put(i.player(),i);
        for(var i:allCompleted())if(i.quest()!=null==quests){part.completed.computeIfAbsent(i.player(),p->new ArrayList<>()).add(i);part.scores.put(i.id(),scores.get(i.id()));}
        if(quests)news.forEach((player,all)->part.news.put(player,new ArrayList<>(all)));
        return part;
    }
    /** Adds another record to this one, or changes nothing. */
    public void join(ContractJournal other){
        Set<UUID> ids=new HashSet<>();
        for(var journal:List.of(this,other))for(var list:List.of(journal.allActive(),journal.allCompleted()))for(var i:list)if(!ids.add(i.id()))throw new IllegalArgumentException("Contract on record twice");
        if(other.active.keySet().stream().anyMatch(aside::containsKey))throw new IllegalArgumentException("Two contracts put aside for one player");
        other.active.forEach((player,i)->{if(active.putIfAbsent(player,i)!=null)aside.put(player,i);});
        other.completed.forEach((player,runs)->completed.computeIfAbsent(player,p->new ArrayList<>()).addAll(runs));
        scores.putAll(other.scores);
        other.news.forEach((player,all)->all.forEach(text->tell(player,text)));
    }
    public void restore(List<ContractInstance> active,List<ContractInstance> completed){restore(active,completed,List.of(),true);}
    public void restore(List<ContractInstance> active,List<ContractInstance> completed,List<ScoreEntry> saved,boolean migrate){
        this.active.clear();this.completed.clear();scores.clear();aside.clear();news.clear();Set<UUID> ids=new HashSet<>();Map<UUID,ContractInstance> finished=new HashMap<>();
        for(var i:active)if(!ids.add(i.id())||!accept(i))throw new IllegalArgumentException("Duplicate or completed active contract");
        for(var i:completed){if(!i.complete()||!ids.add(i.id()))throw new IllegalArgumentException("Bad completed contract");this.completed.computeIfAbsent(i.player(),p->new ArrayList<>()).add(i);finished.put(i.id(),i);}
        for(var s:saved){var i=finished.get(s.instance());if(i==null||!i.player().equals(s.player())||!i.definition().equals(s.definition())||s.completedTick()<i.acceptedTick()||s.completedTick()>i.deadlineTick()||s.elapsedTicks()!=s.completedTick()-i.acceptedTick()||s.score()!=i.scoring().score(i,s.completedTick())||scores.putIfAbsent(s.instance(),s)!=null)throw new IllegalArgumentException("Invalid score history");}
        for(var i:finished.values())if(!scores.containsKey(i.id())){if(!migrate)throw new IllegalArgumentException("Missing completed score");scores.put(i.id(),entry(i,i.deadlineTick(),i.player().toString()));}
    }
}
