package io.github.brooswitminecraft.couriercraft.contracts;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import com.google.gson.JsonParser;
import static org.junit.jupiter.api.Assertions.*;
class ContractFoundationTest {
 @Test void bundledCatalogAndRanks() throws Exception {
  Path base=Path.of("src/main/resources/data/dynamiccontracts/dynamic_contracts");
  Map<String,ContractDefinition> defs=new HashMap<>();Map<String,ContractCatalog.Role> roles=new HashMap<>();
  try(var files=Files.list(base.resolve("contracts"))){for(Path f:files.toList()){String id="dynamiccontracts:"+f.getFileName().toString().replace(".json","");defs.put(id,ContractCatalog.parseContract(id,Files.newBufferedReader(f)));}}
  try(var files=Files.list(base.resolve("roles"))){for(Path f:files.toList()){String id="dynamiccontracts:"+f.getFileName().toString().replace(".json","");roles.put(id,ContractCatalog.parseRole(id,JsonParser.parseString(Files.readString(f))));}}
  var catalog=new ContractCatalog.Snapshot(defs,roles);
  assertEquals(8,catalog.contracts().size());assertEquals(5,catalog.roles().size());
  assertFalse(defs.get("dynamiccontracts:regional_courier").available(1));assertTrue(defs.get("dynamiccontracts:regional_courier").available(3));
  assertThrows(IllegalArgumentException.class,()->new ContractCatalog.Snapshot(Map.of(),roles));
 }
 @Test void exactGroupAndSaveRoundTrip() throws Exception {
  var d=ContractCatalog.parseContract("bounty",Files.newBufferedReader(Path.of("src/main/resources/data/dynamiccontracts/dynamic_contracts/contracts/bounty.json")));
  UUID player=UUID.randomUUID(),issuer=UUID.randomUUID(),id=UUID.randomUUID();
  var source=new ContractInstance.Target("minecraft:overworld",0,64,0,issuer,0,0);var site=new ContractInstance.Target("minecraft:overworld",75,64,20,null,0,0);
  var i=ContractInstance.materialize(id,player,d,Map.of("source",source,"site",site),200,3);
  assertFalse(site.reached("minecraft:the_nether",75,20,10));assertTrue(site.reached("minecraft:overworld",75,20,10));
  var journal=new ContractJournal();assertTrue(journal.accept(i));assertFalse(journal.accept(i));var next=i.advance();assertTrue(journal.replace(i,next));assertFalse(journal.replace(i,next));
  assertEquals(5,next.current().step().count());List<UUID> group=java.util.stream.Stream.generate(UUID::randomUUID).limit(5).toList();
  var spawned=next.encounter(group);assertTrue(journal.replace(next,spawned));assertSame(spawned,spawned.defeat(UUID.randomUUID()));
  for(UUID target:group){var dead=spawned.defeat(target);assertTrue(journal.replace(spawned,dead));assertSame(dead,dead.defeat(target));spawned=dead;}
  assertTrue(spawned.allDefeated());
  String saved=ContractCatalog.GSON.toJson(spawned);var restored=ContractCatalog.GSON.fromJson(saved,ContractInstance.class);assertEquals(spawned,restored);
  var reopened=new ContractJournal();reopened.restore(List.of(restored),List.of());while(!restored.complete()){var advanced=restored.advance();assertTrue(reopened.replace(restored,advanced));restored=advanced;}
  assertEquals(1,reopened.completed(player).size());assertFalse(reopened.accept(restored));assertEquals(1,reopened.rank(player));
 }
 @Test void deterministicTieExpiryAndOneScorePerCompletion() throws Exception {
  var d=ContractCatalog.parseContract("race",Files.newBufferedReader(Path.of("src/main/resources/data/dynamiccontracts/dynamic_contracts/contracts/local_circuit.json")));
  var target=new ContractInstance.Target("minecraft:overworld",0,64,0,null,0,0);var map=Map.of("source",target,"p1",target,"p2",target,"p3",target);
  UUID a=UUID.fromString("00000000-0000-0000-0000-000000000001"),b=UUID.fromString("00000000-0000-0000-0000-000000000002");var j=new ContractJournal();
  for(UUID p:List.of(b,a)){var i=ContractInstance.materialize(UUID.randomUUID(),p,d,map,100,1);assertTrue(j.accept(i));while(!i.complete()){var n=i.advance();assertTrue(j.replace(i,n,200,"Player"+p));assertFalse(j.replace(i,n,200,"Player"+p));i=n;}}
  var board=j.leaderboard("race",10);assertEquals(2,board.size());assertEquals(a,board.getFirst().player());assertEquals(board.get(0).score(),board.get(1).score());
  var expired=ContractInstance.materialize(UUID.randomUUID(),a,d,map,300,1);assertTrue(j.accept(expired));assertTrue(j.expire(expired));assertTrue(j.scoreFor(expired.id()).isEmpty());assertEquals(2,j.allScores().size());
  var reopened=new ContractJournal();reopened.restore(j.allActive(),j.allCompleted(),j.allScores(),false);assertEquals(board,reopened.leaderboard("race",10));assertThrows(IllegalArgumentException.class,()->reopened.restore(j.allActive(),j.allCompleted(),List.of(),false));
 }
}
