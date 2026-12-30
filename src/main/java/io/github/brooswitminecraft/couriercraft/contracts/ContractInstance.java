package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.*;

import static io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;

/** Resolved immutable instance: datapack reloads, villager movement and daily rotations do not reroll an accepted route. */
public record ContractInstance(UUID id, UUID player, String definition, String title,
        long acceptedTick, long deadlineTick, int reward, double difficulty,
        List<ResolvedStep> steps, int cursor, List<UUID> spawned, Set<UUID> defeated,ContractScoring scoring,int acceptedRank,Double plannedDistance,
        /* null for a plain list of steps */ Quest quest) {
    public ContractInstance(UUID id,UUID player,String definition,String title,long acceptedTick,long deadlineTick,int reward,double difficulty,List<ResolvedStep> steps,int cursor,List<UUID> spawned,Set<UUID> defeated,ContractScoring scoring,int acceptedRank,Double plannedDistance){this(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,steps,cursor,spawned,defeated,scoring,acceptedRank,plannedDistance,null);}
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
        if(quest!=null&&(quest.nodes().size()!=steps.size()||cursor!=quest.cursor()||plannedDistance==null))throw new IllegalArgumentException("Invalid resolved quest");
    }
    private ContractInstance with(List<ResolvedStep> steps,int cursor,List<UUID> spawned,Set<UUID> defeated,Quest quest){
        return new ContractInstance(id,player,definition,title,acceptedTick,deadlineTick,reward,difficulty,steps,cursor,spawned,defeated,scoring,acceptedRank,plannedDistance,quest);
    }
    /** The same offer from its start, taken by this player now. */
    public ContractInstance accepted(UUID player,long now,long duration){
        return new ContractInstance(id,player,definition,title,now,now+duration,reward,difficulty,steps,0,List.of(),Set.of(),scoring,acceptedRank,plannedDistance,quest==null?null:Quest.start(quest.nodes(),quest.wards(),now));
    }
    /** Everything the player can work on now. A plain list has one step at a time. */
    public List<Integer> open(){return complete()?List.of():quest==null?List.of(cursor):quest.open();}
    public boolean done(int n){return quest==null?n<cursor:quest.state(n)==Quest.State.DONE;}
    /** The reward can't be reached any more, or a bad ending has opened. */
    public boolean failed(){return quest!=null&&!complete()&&(quest.lost()||quest.loss()!=null||ending()>=0);}
    /** Ended through nothing the player did or let happen. */
    public boolean blameless(){return quest!=null&&quest.loss()==Quest.Loss.GONE;}
    private int ending(){for(int n:quest.open())if(steps.get(n).step().action()==Action.FAIL)return n;return -1;}
    /** Why a failed contract failed, in the words of its data. */
    public String failure(){
        if(!failed())throw new IllegalStateException("Not failed");
        if(quest.loss()!=null)return quest.loss()==Quest.Loss.DEAD?"The villager who had to live has died.":"The villager can't be found any more.";
        int end=ending();if(end>=0)return steps.get(end).step().description();
        int last=-1;for(int n=0;n<steps.size();n++)if(quest.state(n)==Quest.State.FAILED&&(last<0||quest.marks().get(n).since()>=quest.marks().get(last).since()))last=n;
        return last<0?"There is no way left to finish it.":"Not in time: "+steps.get(last).step().description();
    }
    public boolean late(int n,long now){return quest!=null&&quest.late(n,now);}
    /** One open step is done. */
    public ContractInstance finish(int n,long now){
        if(quest==null){if(n!=cursor||complete())throw new IllegalStateException("Not the current step");return advance();}
        var next=quest.finish(n,now);return with(steps,next.cursor(),spawned,defeated,next);
    }
    public ContractInstance fail(int n,long now){
        if(quest==null)throw new IllegalStateException("Only a named objective can fail");
        var next=quest.fail(n,now);return with(steps,next.cursor(),spawned,defeated,next);
    }
    /** Whether the other state is this one or follows from it by one finished or failed step. */
    boolean leadsTo(ContractInstance next){
        if(quest==null||next.quest()==null)return quest==next.quest()&&next.cursor()>=cursor&&next.cursor()<=cursor+1;
        return quest.leadsTo(next.quest());
    }
    public boolean complete(){return cursor==steps.size();}
    public ResolvedStep current(){if(complete())throw new IllegalStateException("Completed");return steps.get(cursor);}
    public boolean expired(long now){return now>deadlineTick;}
    public ContractInstance advance(){
        if(quest!=null)throw new IllegalStateException("A quest goes on by its named objectives");
        return complete()?this:with(steps,cursor+1,spawned,defeated,null);
    }
    /** Resolve a prospective village participant once when its real chunk and actors are loaded. */
    public ContractInstance bindCurrent(UUID participant,int x,int y,int z){return bind(cursor,participant,x,y,z);}
    public ContractInstance bind(int n,UUID participant,int x,int y,int z){
        if(!open().contains(n))throw new IllegalStateException("Not an open step");
        var current=steps.get(n);var t=current.target();
        if(t.participant()!=null)throw new IllegalStateException("Participant already bound");
        if(!current.step().action().meets())throw new IllegalStateException("Not a participant step");
        var revised=new ArrayList<>(steps);var found=new Target(t.dimension(),x,y,z,participant,t.regionX(),t.regionZ(),t.profession());
        revised.set(n,new ResolvedStep(current.step(),found));
        // In a quest one selector is one villager, whichever objective meets it first.
        if(quest!=null)revised.replaceAll(row->row.step().target().equals(current.step().target())&&row.target().equals(t)?new ResolvedStep(row.step(),found):row);
        return with(revised,cursor,spawned,defeated,known(quest,current.step().target(),t,found));
    }
    private static Quest known(Quest quest,String who,Target was,Target found){
        if(quest!=null)for(int w=0;w<quest.wards().size();w++){var ward=quest.wards().get(w);if(ward.who().equals(who)&&ward.at().equals(was))return quest.with(w,ward.seen(found));}
        return quest;
    }
    /** Resolves, once, the villager of an open escort that nothing else has met yet. */
    public ContractInstance meet(int n,UUID person,int x,int y,int z){
        int w=quest==null||!open().contains(n)?-1:quest.ward(n);
        if(w<0||quest.wards().get(w).person()!=null)throw new IllegalStateException("Nobody to meet");
        var ward=quest.wards().get(w);var t=ward.at();var found=new Target(t.dimension(),x,y,z,person,t.regionX(),t.regionZ(),t.profession());
        var revised=new ArrayList<>(steps);revised.replaceAll(row->row.step().target().equals(ward.who())&&row.target().equals(t)?new ResolvedStep(row.step(),found):row);
        return with(revised,cursor,spawned,defeated,known(quest,ward.who(),t,found));
    }
    private ContractInstance ward(int w,Quest.Ward next){return with(steps,cursor,spawned,defeated,quest.with(w,next));}
    /** The villager was found here. */
    public ContractInstance seen(int w,String dimension,int x,int y,int z){
        var ward=quest.wards().get(w);var t=ward.at();return ward(w,ward.seen(new Target(dimension,x,y,z,t.participant(),t.regionX(),t.regionZ(),t.profession())));
    }
    public ContractInstance walk(int w,Quest.Walk walk){return ward(w,quest.wards().get(w).walk(walk));}
    /** @param since 0 if it can't be told, because its land isn't loaded */
    public ContractInstance missing(int w,long since){return ward(w,quest.wards().get(w).missing(since));}
    public ContractInstance lose(int w,Quest.Loss loss){return ward(w,quest.wards().get(w).lost(loss));}
    /** Whether only the whereabouts of the contract's villagers differ, and each is still the same one. */
    boolean sameWalk(ContractInstance next){
        return quest!=null&&next.quest()!=null&&quest.wards().size()==next.quest().wards().size()&&with(steps,cursor,spawned,defeated,new Quest(quest.nodes(),quest.marks(),next.quest().wards())).equals(next)
            &&java.util.stream.IntStream.range(0,quest.wards().size()).allMatch(w->Objects.equals(quest.wards().get(w).person(),next.quest().wards().get(w).person()));
    }
    /** Where the player is sent for this step: to its target, or first to the villager who isn't walking along. */
    public Target marker(int n){
        int w=quest==null?-1:quest.ward(n);
        return w<0||quest.wards().get(w).walk()==Quest.Walk.FOLLOWS?steps.get(n).target():quest.wards().get(w).at();
    }
    /** A group that finds no dry ground waits nearer to the plan's next other stop. Finished steps, score and pay stay as accepted. */
    public ContractInstance nearer(int blocks){return nearer(cursor,blocks);}
    public ContractInstance nearer(int at,int blocks){
        if(!waiting(at))throw new IllegalStateException("Not a waiting encounter");
        var site=steps.get(at).target();
        var home=java.util.stream.IntStream.range(at,steps.size()).filter(n->!settled(n)).mapToObj(n->steps.get(n).target()).filter(t->t.x()!=site.x()||t.z()!=site.z()).findFirst().orElse(null);
        if(home==null||!home.dimension().equals(site.dimension()))return this;
        double share=Math.min(1,blocks/Math.hypot((double)home.x()-site.x(),(double)home.z()-site.z()));
        var next=new Target(site.dimension(),site.x()+(int)Math.round(((double)home.x()-site.x())*share),site.y(),site.z()+(int)Math.round(((double)home.z()-site.z())*share),site.participant(),site.regionX(),site.regionZ(),site.profession());
        var revised=new ArrayList<>(steps);
        for(int n=0;n<revised.size();n++)if(!settled(n)&&revised.get(n).target().equals(site))revised.set(n,new ResolvedStep(revised.get(n).step(),next));
        return with(revised,cursor,spawned,defeated,quest);
    }
    private boolean settled(int n){return quest==null?n<cursor:quest.state(n).settled();}
    private boolean waiting(int n){return open().contains(n)&&steps.get(n).step().action()==Action.SPAWN_ENCOUNTER&&(quest!=null||spawned.isEmpty());}
    /** The step that brought the group which this step is about. A plain list has at most one, or none: -1. */
    public int group(int n){
        if(quest!=null)return Quest.source(quest.nodes(),steps.stream().map(ResolvedStep::step).toList(),n);
        for(int at=0;at<steps.size();at++)if(steps.get(at).step().action()==Action.SPAWN_ENCOUNTER)return at;
        return -1;
    }
    /** Fixed by contract, objective and number, so a repeated try finds the same ones and no two groups share anybody. */
    public UUID member(int at,int number){return named((quest==null?"":quest.nodes().get(at).name()+":")+number,"encounter");}
    /** One proof for each group. */
    public UUID proof(int at){return named(quest==null?"":quest.nodes().get(at).name(),"proof");}
    private UUID named(String which,String what){return UUID.nameUUIDFromBytes((id+":"+what+(which.isEmpty()?"":":"+which)).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    /** Everybody whom the encounter at this step brought. */
    public List<UUID> members(int at){
        if(quest==null)return spawned;
        return done(at)?java.util.stream.IntStream.range(0,steps.get(at).step().count()).mapToObj(n->member(at,n)).toList():List.of();
    }
    /** The encounter that this one belongs to, or -1. */
    public int groupOf(UUID entity){
        if(spawned.contains(entity))for(int at=0;at<steps.size();at++)if(steps.get(at).step().action()==Action.SPAWN_ENCOUNTER&&members(at).contains(entity))return at;
        return -1;
    }
    public boolean allDefeated(int at){return !members(at).isEmpty()&&defeated.containsAll(members(at));}
    /** Whether somebody still wants the proof of this group. In a plain list it always drops, as it did before quests. */
    public boolean wantsProof(int at){
        if(quest==null)return true;
        for(int n=0;n<steps.size();n++)if(steps.get(n).step().action()==Action.RETURN_PROOF&&!settled(n)&&group(n)==at)return true;
        return false;
    }
    public ContractInstance encounter(List<UUID> ids){return encounter(cursor,ids,acceptedTick);}
    public ContractInstance encounter(int n,List<UUID> ids,long now){
        if(!waiting(n)||ids.isEmpty()||new HashSet<>(ids).size()!=ids.size())
            throw new IllegalStateException("Encounter already materialized or wrong step");
        var next=finish(n,now);
        if(quest==null)return next.with(steps,next.cursor(),ids,Set.of(),null);
        if(!next.members(n).equals(ids))throw new IllegalStateException("Not the group of this objective");
        var everybody=new ArrayList<>(spawned);everybody.addAll(ids);
        return next.with(steps,next.cursor(),everybody,defeated,next.quest());
    }
    public ContractInstance defeat(UUID entity){
        if(!spawned.contains(entity)||defeated.contains(entity)||complete())return this;
        Set<UUID> next=new HashSet<>(defeated);next.add(entity);
        return with(steps,cursor,spawned,next,quest);
    }
    /** Everybody of every group that came so far. */
    public boolean allDefeated(){return !spawned.isEmpty()&&defeated.size()==spawned.size();}
    public static ContractInstance materialize(UUID id,UUID player,ContractDefinition definition,Map<String,Target> targets,long now,int rank){
        Target origin=definition.selectors().entrySet().stream().filter(e->e.getValue().kind()==ContractDefinition.Selection.SOURCE).sorted(Map.Entry.comparingByKey()).map(e->targets.get(e.getKey())).filter(Objects::nonNull).findFirst().orElse(null);
        return materialize(id,player,definition,targets,now,rank,origin);
    }
    /** Production supplies the actual provider origin, including definitions without a SOURCE selector. */
    public static ContractInstance materialize(UUID id,UUID player,ContractDefinition definition,Map<String,Target> targets,long now,int rank,Target origin){
        List<ResolvedStep> steps=new ArrayList<>();
        for(var step:definition.steps()){
            Target target=Objects.requireNonNull(targets.get(step.target()),"Unresolved selector "+step.target());
            int count=step.count();
            if(step.action()==Action.RESOURCE_TURN_IN)count=Math.min(4096,count*rank);
            if(step.action()==Action.SPAWN_ENCOUNTER&&count>1)count=Math.min(EncounterLayout.MAX_GROUP,count+rank-1);
            if(count!=step.count())step=new ContractDefinition.Step(step.action(),step.target(),step.item(),count,step.entity(),step.radius(),step.description());
            steps.add(new ResolvedStep(step,target));
        }
        var nodes=definition.objectives();
        var wards=definition.wards().stream().map(who->Quest.Ward.of(who,definition.keepAlive().contains(who),Objects.requireNonNull(targets.get(who),"Unresolved selector "+who))).toList();
        java.util.function.IntFunction<Target> from=n->nodes.isEmpty()||nodes.get(n).who().isEmpty()?null:targets.get(nodes.get(n).who());
        // What the board promises must hold however the quest is finished, so its shortest way counts. Longer ones earn score.
        double distance=nodes.isEmpty()?route(steps,origin,from,n->true):Quest.ways(nodes).getLast().stream().mapToDouble(way->route(steps,origin,from,way::did)).min().orElseThrow();
        int reward=Math.clamp((int)Math.round((definition.baseReward()+distance*definition.rewardPerBlock())*(1+(rank-1)*.15)),1,4096);
        return new ContractInstance(id,player,definition.id(),definition.title(),now,Math.addExact(now,definition.deadlineTicks()),reward,definition.difficulty(),steps,0,List.of(),Set.of(),definition.scoring(),rank,distance,nodes.isEmpty()?null:Quest.start(nodes,wards,now));
    }
    /** From the provider through every step that counts, in order. An escort starts where its villager is. The reward itself is no travel. */
    private static double route(List<ResolvedStep> steps,Target origin,java.util.function.IntFunction<Target> from,java.util.function.IntPredicate counts){
        double distance=0;Target prev=origin;
        for(int n=0;n<steps.size();n++){
            if(!counts.test(n))continue;
            var target=steps.get(n).target();var start=from.apply(n);
            if(start!=null){if(prev!=null)distance+=Math.hypot((double)start.x()-prev.x(),(double)start.z()-prev.z());prev=start;}
            if(prev!=null&&steps.get(n).step().action()!=Action.REWARD)distance+=Math.hypot((double)target.x()-prev.x(),(double)target.z()-prev.z());
            prev=target;
        }
        return distance;
    }
}
