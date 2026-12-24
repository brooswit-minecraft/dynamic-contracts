package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.*;

/** The one-active invariant and compare-and-replace transition gate are independent of Minecraft. */
public final class ContractJournal {
    private final Map<UUID,ContractInstance> active = new HashMap<>();
    private final Map<UUID,List<ContractInstance>> completed = new HashMap<>();
    public Optional<ContractInstance> active(UUID player){return Optional.ofNullable(active.get(player));}
    public boolean accept(ContractInstance i){return !i.complete()&&completed(i.player()).stream().noneMatch(c->c.id().equals(i.id()))&&active.putIfAbsent(i.player(),i)==null;}
    public boolean replace(ContractInstance expected,ContractInstance next){
        if(!expected.id().equals(next.id())||!expected.player().equals(next.player())||!expected.steps().equals(next.steps())||
                next.cursor()<expected.cursor()||next.cursor()>expected.cursor()+1||!active.replace(expected.player(),expected,next))return false;
        if(next.complete()){
            active.remove(next.player(),next);
            completed.computeIfAbsent(next.player(),p->new ArrayList<>()).add(next);
        }
        return true;
    }
    public boolean bind(ContractInstance expected,ContractInstance next){
        if(expected.complete()||next.complete()||expected.cursor()!=next.cursor())return false;
        var target=next.current().target();if(target.participant()==null)return false;
        try {if(!expected.bindCurrent(target.participant(),target.x(),target.y(),target.z()).equals(next))return false;}catch(IllegalStateException invalid){return false;}
        return active.replace(expected.player(),expected,next);
    }
    public boolean expire(ContractInstance i){return active.remove(i.player(),i);}
    public int rank(UUID player){return Math.min(5,1+completed(player).size()/3);}
    public List<ContractInstance> completed(UUID player){return List.copyOf(completed.getOrDefault(player,List.of()));}
    public List<ContractInstance> allActive(){return List.copyOf(active.values());}
    public List<ContractInstance> allCompleted(){return completed.values().stream().flatMap(List::stream).toList();}
    public void restore(List<ContractInstance> active,List<ContractInstance> completed){
        this.active.clear();this.completed.clear();Set<UUID> ids=new HashSet<>();
        for(var i:active)if(!ids.add(i.id())||!accept(i))throw new IllegalArgumentException("Duplicate or completed active contract");
        for(var i:completed){if(!i.complete()||!ids.add(i.id()))throw new IllegalArgumentException("Bad completed contract");this.completed.computeIfAbsent(i.player(),p->new ArrayList<>()).add(i);}
    }
}
