package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.*;

import static io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;

/** Resolved immutable instance: datapack reloads, villager movement and daily rotations do not reroll an accepted route. */
public record ContractInstance(UUID id, UUID player, String definition, String title,
        long acceptedTick, long deadlineTick, int reward, double difficulty,
        List<ResolvedStep> steps, int cursor, List<UUID> spawned, Set<UUID> defeated,ContractScoring scoring,int acceptedRank,Double plannedDistance) {
    public ContractInstance(UUID id,UUID player,String definition,String title,long acceptedTick,long deadlineTick,int reward,double difficulty,List<ResolvedStep> steps,int cursor,List<UUID> spawned,Set<UUID> defeated){this(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,steps,cursor,spawned,defeated,ContractScoring.DEFAULT,1,null);}
    public record Target(String dimension,int x,int y,int z,UUID participant,int regionX,int regionZ,String profession){
        public Target(String dimension,int x,int y,int z,UUID participant,int regionX,int regionZ){this(dimension,x,y,z,participant,regionX,regionZ,"");}
        public Target {Objects.requireNonNull(dimension);profession=profession==null?"":profession;}
        public boolean reached(String dimension,int x,int z,int radius){
            long dx=(long)this.x-x,dz=(long)this.z-z;
            return this.dimension.equals(dimension)&&Math.abs(dx)<=radius&&Math.abs(dz)<=radius&&dx*dx+dz*dz<=(long)radius*radius;
        }
    }
    public record ResolvedStep(ContractDefinition.Step step, Target target){
        public ResolvedStep {Objects.requireNonNull(step);Objects.requireNonNull(target);}
    }
    public ContractInstance {
        Objects.requireNonNull(id);Objects.requireNonNull(player);Objects.requireNonNull(definition);Objects.requireNonNull(title);
        steps=List.copyOf(steps);spawned=List.copyOf(spawned);defeated=Set.copyOf(defeated);scoring=scoring==null?ContractScoring.DEFAULT:scoring;acceptedRank=acceptedRank==0?1:acceptedRank;if(acceptedRank<1||acceptedRank>5)throw new IllegalArgumentException("Bad accepted rank");if(plannedDistance!=null&&(!Double.isFinite(plannedDistance)||plannedDistance<0))throw new IllegalArgumentException("Bad planned route distance");
        if(deadlineTick<=acceptedTick||steps.isEmpty()||cursor<0||cursor>steps.size()||reward<1||reward>4096||
                !new HashSet<>(spawned).containsAll(defeated)) throw new IllegalArgumentException("Invalid resolved contract");
    }
    public boolean complete(){return cursor==steps.size();}
    public ResolvedStep current(){if(complete())throw new IllegalStateException("Completed");return steps.get(cursor);}
    public boolean expired(long now){return now>deadlineTick;}
    public ContractInstance advance(){return complete()?this:new ContractInstance(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,steps,cursor+1,spawned,defeated,scoring,acceptedRank,plannedDistance);}
    /** Resolve a prospective village participant once when its real chunk and actors are loaded. */
    public ContractInstance bindCurrent(UUID participant,int x,int y,int z){
        var current=current();var t=current.target();
        if(t.participant()!=null)throw new IllegalStateException("Participant already bound");
        if(current.step().action()!=Action.TAKE_PARCEL&&current.step().action()!=Action.GIVE_PARCEL&&current.step().action()!=Action.RETURN_PROOF)throw new IllegalStateException("Not a participant step");
        var revised=new ArrayList<>(steps);revised.set(cursor,new ResolvedStep(current.step(),new Target(t.dimension(),x,y,z,participant,t.regionX(),t.regionZ(),t.profession())));
        return new ContractInstance(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,revised,cursor,spawned,defeated,scoring,acceptedRank,plannedDistance);
    }
    /** A group that finds no dry ground waits nearer to the plan's next other stop. Finished steps, score and pay stay as accepted. */
    public ContractInstance nearer(int blocks){
        if(current().step().action()!=Action.SPAWN_ENCOUNTER||!spawned.isEmpty())throw new IllegalStateException("Not a waiting encounter");
        var site=current().target();
        var home=steps.subList(cursor,steps.size()).stream().map(ResolvedStep::target).filter(t->t.x()!=site.x()||t.z()!=site.z()).findFirst().orElse(null);
        if(home==null||!home.dimension().equals(site.dimension()))return this;
        double share=Math.min(1,blocks/Math.hypot((double)home.x()-site.x(),(double)home.z()-site.z()));
        var next=new Target(site.dimension(),site.x()+(int)Math.round(((double)home.x()-site.x())*share),site.y(),site.z()+(int)Math.round(((double)home.z()-site.z())*share),site.participant(),site.regionX(),site.regionZ(),site.profession());
        var revised=new ArrayList<>(steps);
        for(int n=cursor;n<revised.size();n++)if(revised.get(n).target().equals(site))revised.set(n,new ResolvedStep(revised.get(n).step(),next));
        return new ContractInstance(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,revised,cursor,spawned,defeated,scoring,acceptedRank,plannedDistance);
    }
    public ContractInstance encounter(List<UUID> ids){
        if(current().step().action()!=Action.SPAWN_ENCOUNTER||!spawned.isEmpty()||ids.isEmpty()||new HashSet<>(ids).size()!=ids.size())
            throw new IllegalStateException("Encounter already materialized or wrong step");
        return new ContractInstance(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,steps,cursor+1,ids,Set.of(),scoring,acceptedRank,plannedDistance);
    }
    public ContractInstance defeat(UUID entity){
        if(!spawned.contains(entity)||defeated.contains(entity)||complete())return this;
        Set<UUID> next=new HashSet<>(defeated);next.add(entity);
        return new ContractInstance(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,steps,cursor,spawned,next,scoring,acceptedRank,plannedDistance);
    }
    public boolean allDefeated(){return !spawned.isEmpty()&&defeated.size()==spawned.size();}
    public static ContractInstance materialize(UUID id,UUID player,ContractDefinition definition,Map<String,Target> targets,long now,int rank){
        Target origin=definition.selectors().entrySet().stream().filter(e->e.getValue().kind()==ContractDefinition.Selection.SOURCE).sorted(Map.Entry.comparingByKey()).map(e->targets.get(e.getKey())).filter(Objects::nonNull).findFirst().orElse(null);
        return materialize(id,player,definition,targets,now,rank,origin);
    }
    /** Production supplies the actual provider origin, including definitions without a SOURCE selector. */
    public static ContractInstance materialize(UUID id,UUID player,ContractDefinition definition,Map<String,Target> targets,long now,int rank,Target origin){
        List<ResolvedStep> steps=new ArrayList<>();
        double distance=0;Target prev=origin;
        for(var step:definition.steps()){
            Target target=Objects.requireNonNull(targets.get(step.target()),"Unresolved selector "+step.target());
            if(prev!=null&&step.action()!=Action.REWARD)distance+=Math.hypot((double)target.x()-prev.x(),(double)target.z()-prev.z());
            int count=step.count();
            if(step.action()==Action.RESOURCE_TURN_IN)count=Math.min(4096,count*rank);
            if(step.action()==Action.SPAWN_ENCOUNTER&&count>1)count=Math.min(EncounterLayout.MAX_GROUP,count+rank-1);
            if(count!=step.count())step=new ContractDefinition.Step(step.action(),step.target(),step.item(),count,step.entity(),step.radius(),step.description());
            steps.add(new ResolvedStep(step,target));prev=target;
        }
        int reward=Math.clamp((int)Math.round((definition.baseReward()+distance*definition.rewardPerBlock())*(1+(rank-1)*.15)),1,4096);
        return new ContractInstance(id,player,definition.id(),definition.title(),now,Math.addExact(now,definition.deadlineTicks()),reward,definition.difficulty(),steps,0,List.of(),Set.of(),definition.scoring(),rank,distance);
    }
}
