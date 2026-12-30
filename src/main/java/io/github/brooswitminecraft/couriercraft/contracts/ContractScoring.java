package io.github.brooswitminecraft.couriercraft.contracts;

import java.util.*;
import static io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;

/** Integer data-defined scoring, calculated only from the accepted plan and authoritative server completion tick. */
public record ContractScoring(int base,int per100Blocks,int perItem,int perKill,int perCheckpoint,int perRank,int perSecondRemaining,
        /* null where the data names none, so that plain contracts are saved as before */ Integer perEscort) {
    public ContractScoring(int base,int per100Blocks,int perItem,int perKill,int perCheckpoint,int perRank,int perSecondRemaining){this(base,per100Blocks,perItem,perKill,perCheckpoint,perRank,perSecondRemaining,null);}
    public static final ContractScoring DEFAULT=new ContractScoring(100,10,2,30,20,25,1);
    public ContractScoring {
        for(int n:new int[]{base,per100Blocks,perItem,perKill,perCheckpoint,perRank,perSecondRemaining,perEscort==null?0:perEscort})if(n<0||n>10000)throw new IllegalArgumentException("Invalid scoring weight");
        if(base<1)throw new IllegalArgumentException("Every completed contract needs positive base score");
    }
    public int score(ContractInstance i,long completedTick){
        double distance=0;ContractInstance.Target previous=i.steps().getLast().target();long cargo=0,checkpoints=0,escorts=0;
        for(int n=0;n<i.steps().size();n++){
            var row=i.steps().get(n);
            var step=row.step();if(step.action()!=Action.REWARD&&previous!=null)distance+=Math.hypot((double)row.target().x()-previous.x(),(double)row.target().z()-previous.z());
            previous=row.target();
            if(i.quest()!=null&&!i.done(n))continue; // of a quest with several ways only what was done counts
            if(step.action()==Action.RESOURCE_TURN_IN)cargo+=step.count();
            if(step.action()==Action.CHECKPOINT)checkpoints++;
            if(step.action()==Action.ESCORT)escorts++;
        }
        // Old saved completions lack a planned-distance snapshot; reproduce their original score exactly.
        if(i.plannedDistance()!=null)distance=i.plannedDistance();
        long remaining=Math.max(0,Math.min(i.deadlineTick()-i.acceptedTick(),i.deadlineTick()-completedTick))/20;
        long score=base+(long)Math.floor(distance*per100Blocks/100.0)+cargo*perItem+(long)i.defeated().size()*perKill+checkpoints*perCheckpoint+(long)Math.max(0,i.acceptedRank()-1)*perRank+remaining*perSecondRemaining+(perEscort==null?0:escorts*perEscort);
        return (int)Math.min(Integer.MAX_VALUE,score);
    }
    public String rule(){return "Base "+base+"; +"+per100Blocks+"/100 blocks, +"+perItem+"/cargo, +"+perKill+"/kill, +"+perCheckpoint+"/checkpoint, +"+perRank+"/extra rank, +"+perSecondRemaining+"/second left"+(perEscort==null?"":", +"+perEscort+"/escort");}
}
