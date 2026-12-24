package io.github.brooswitminecraft.couriercraft.contracts;

import com.google.gson.*;
import java.io.Reader;
import java.util.*;

/** Pure data parser. A complete snapshot is validated before it replaces a server's current catalog. */
public final class ContractCatalog {
    public static final Gson GSON = new Gson();
    public record Role(String id, String title, String profession, String jobSite, List<String> offers) {
        public Role(String id,String profession,String jobSite,List<String> offers){this(id,id,profession,jobSite,offers);}
        public Role {
            Objects.requireNonNull(id); Objects.requireNonNull(profession);
            if(title==null||title.isBlank()||title.length()>60)throw new IllegalArgumentException("Invalid role title");
            jobSite = jobSite == null ? "" : jobSite; offers = List.copyOf(offers);
            if (offers.isEmpty() || offers.size() > 32) throw new IllegalArgumentException("Invalid role offer list");
        }
    }
    public record Snapshot(Map<String,ContractDefinition> contracts, Map<String,Role> roles) {
        public Snapshot {
            contracts=Map.copyOf(contracts); roles=Map.copyOf(roles);
            for (Role role : roles.values()) for (String id:role.offers())
                if (!contracts.containsKey(id)) throw new IllegalArgumentException("Unknown contract "+id+" for "+role.id());
        }
        public static Snapshot empty(){return new Snapshot(Map.of(),Map.of());}
    }
    private ContractCatalog(){}
    public static ContractDefinition parseContract(String id, JsonElement json) {
        JsonObject o=json.getAsJsonObject();
        Map<String,ContractDefinition.Selector> selectors=new LinkedHashMap<>();
        for(var e:o.getAsJsonObject("selectors").entrySet()){
            JsonObject q=e.getValue().getAsJsonObject();
            selectors.put(e.getKey(), new ContractDefinition.Selector(ContractDefinition.Selection.valueOf(str(q,"kind").toUpperCase(Locale.ROOT)),
                    integer(q,"min_distance",0),integer(q,"max_distance",0),string(q,"profession","")));
        }
        List<ContractDefinition.Step> steps=new ArrayList<>();
        for(JsonElement e:o.getAsJsonArray("steps")){
            JsonObject q=e.getAsJsonObject();
            steps.add(new ContractDefinition.Step(ContractDefinition.Action.valueOf(str(q,"action").toUpperCase(Locale.ROOT)),
                str(q,"target"),string(q,"item",""),integer(q,"count",0),string(q,"entity",""),
                integer(q,"radius",6),str(q,"description")));
        }
        return new ContractDefinition(id,str(o,"title"),str(o,"description"),integer(o,"min_rank",1),integer(o,"max_rank",5),
                integer(o,"base_reward",1),decimal(o,"reward_per_block",0),integer(o,"deadline_ticks",12000),
                decimal(o,"difficulty",0),selectors,steps,parseScoring(o));
    }
    private static ContractScoring parseScoring(JsonObject o){
        if(!o.has("scoring"))return ContractScoring.DEFAULT;
        JsonObject s=o.getAsJsonObject("scoring");return new ContractScoring(integer(s,"base",100),integer(s,"per_100_blocks",0),integer(s,"per_item",0),integer(s,"per_kill",0),integer(s,"per_checkpoint",0),integer(s,"per_rank",0),integer(s,"per_second_remaining",0));
    }
    public static Role parseRole(String id, JsonElement json){
        JsonObject o=json.getAsJsonObject();List<String> offers=new ArrayList<>();
        for(JsonElement e:o.getAsJsonArray("offers"))offers.add(e.getAsString());
        return new Role(id,string(o,"title",id),str(o,"profession"),string(o,"job_site",""),offers);
    }
    public static ContractDefinition parseContract(String id,Reader reader){return parseContract(id,JsonParser.parseReader(reader));}
    private static String str(JsonObject o,String k){return o.get(k).getAsString();}
    private static String string(JsonObject o,String k,String def){return o.has(k)?str(o,k):def;}
    private static int integer(JsonObject o,String k,int def){return o.has(k)?o.get(k).getAsInt():def;}
    private static double decimal(JsonObject o,String k,double def){return o.has(k)?o.get(k).getAsDouble():def;}
}
