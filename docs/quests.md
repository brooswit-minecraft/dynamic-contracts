# Quests: named objectives

A contract is either a plain list of `steps`, done one after the other, or a set of named `objectives` that can branch, run side by side, run out of time and fail. Both are data. This page is the reference for what works now, and the plan for what is built on it: Rescue Contracts.

- [Writing a quest](#writing-a-quest)
- [Escorts and people who have to live](#escorts-and-people-who-have-to-live)
- [What is saved](#what-is-saved)
- [What an end takes away](#what-an-end-takes-away)
- [Plan](#plan)
- [Defaults that John can change](#defaults-that-john-can-change)

## Writing a quest

Use `objectives` in place of `steps`. Everything else in the file stays the same.

```json
"objectives": {
  "collect": {"action": "take_parcel", "target": "issuer", "radius": 8, "description": "Collect the parcel"},
  "hill":    {"action": "checkpoint", "target": "hill",  "radius": 8, "after": "collect", "choice": "way", "description": "Go over the hill"},
  "river":   {"action": "checkpoint", "target": "river", "radius": 8, "after": "collect", "choice": "way", "description": "Go along the river"},
  "deliver": {"action": "give_parcel", "target": "friend", "radius": 8, "after": {"any": ["hill", "river"]}, "of": "collect", "description": "Hand over the parcel"},
  "pay":     {"action": "reward", "target": "issuer", "after": "deliver", "description": "Get paid"}
}
```

| Key | Meaning |
| --- | --- |
| `after` | What has to be settled before the objective opens: one name, a list of names that must all be done, or an object with `all`, `any` (at least one done) and `failed` (every one of these failed). Without it the objective is open from the start. Only objectives written further up can be named, so none can wait for each other in a circle. |
| `choice` | Finishing one objective closes the others with the same `choice`. |
| `limit_ticks` | The objective fails this long after it opened. The clock is the world's game time, as for the deadline, so it also runs while the player is away. |
| `of` | On `give_parcel`: the `take_parcel` whose parcel is handed over. On `defeat_group` and `return_proof`: the `spawn_encounter` whose group is meant. A quest with one encounter can leave that out. |
| `who` | On `escort`: the selector of the villager who is led to `target`. |
| `height` | On `escort`: how many blocks above or below its destination it may still arrive, 1 to 64. Without it 8. |

All actions of plain steps work. Two more exist only here. `escort` is described [below](#escorts-and-people-who-have-to-live). `fail` is a bad ending: once such an objective opens, the contract has failed, and its `description` tells the player why.

**Success.** `reward` is the last objective and the only one of its kind. When it opens, the contract is done.

**Failure.** A contract fails when a `fail` objective opens, when a villager who has to live dies, or as soon as its reward can't be reached any more. It then ends at once, without pay, score or rank, and the player can accept another. An objective without `limit_ticks` can't fail by itself. Missing an extra that nothing depends on doesn't end the contract.

**Encounters.** A quest can have up to eight `spawn_encounter` objectives, open one after another or at the same time. Each brings a group of its own, with its own kills, its own proof and its own replacement for a lost proof. So a contract can have waves, two camps in any order, or a boss that opens after either. A plain list of `steps` still has one group at most.

**Pay and distance.** The board promises the shortest way through the quest, so a player is never paid less than shown. A longer way or an extra shows in the score, because score counts what was done.

A file is refused as a whole, with the reason in the log, if an objective could never open, if a parcel could be asked for before it was handed out or twice, if a `choice` has one member, if a key inside an objective is misspelled, or if there are more than 512 ways through. An objective can be named by up to 32 letters, digits and underscores.

Eight examples are under `src/gametest/resources/data/questtest`: a choice of way, places in any order with an extra, a second chance after a missed time, a toll that is fought or paid, two camps in any order, a traveller led to an inn, a pilgrim met elsewhere and brought home by one of two ways, and a healer who has to live but stays put. They share no code of their own. They are test data, not in the released jar.

## Escorts and people who have to live

```json
"selectors": {"issuer": {"kind": "source"}, "traveller": {"kind": "local_villager"}, "inn": {"kind": "nearby", "min_distance": 30, "max_distance": 60}},
"objectives": {
  "lead": {"action": "escort", "who": "traveller", "target": "inn", "radius": 6, "description": "Bring the traveller to the inn"},
  "pay":  {"action": "reward", "target": "issuer", "after": "lead", "description": "Get paid"}
}
```

- **Who.** One exact villager, by UUID. A `local_villager` is known when the contract is offered. One from another village is met once, when the player comes within 48 blocks of the place and its land is loaded, as with deliveries. Nobody ever takes their place. Several escorts in one quest can lead the same villager on, and the walk goes on between them.
- **Walking.** Interacting asks the villager to come along, interacting again asks them to wait. They walk with the game's own pathfinding, and boats and minecarts work, because the villager really sits in them. The mod never teleports them. If the player is more than 24 blocks away they stand and wait, and go on once the player is back within 12. Two players can't lead the same villager at once.
- **Arrival.** That villager is alive inside the radius of `target`, and so is the player. Both are at most `height` blocks above or below it, within 6 blocks of each other and no more than 2 blocks higher or lower than each other, so on one floor. Where somebody waits, their own height counts; at any other place it is the ground there, not the top of a tree. In a world with a ceiling, like the Nether, such a place has no known ground, so only the distance between the two counts. While something is missing, the player is told what. All other objectives look only at the horizontal distance, as before. Somebody who already stands there still has to be asked to come along once.
- **Death.** It fails the contract, whatever the cause, and also while the player is away, who is told at the next login. Becoming a zombie or a witch counts as death. What counts is what became of the villager by the end of that tick, not the news of it: a death that another mod calls off, or a change that doesn't happen, is no loss. If a death is called off but leaves the villager without health, the contract waits until they have some again or are gone. No other objective can make up for it, so `after: {"failed": ...}` on an escort is refused. After the last escort that leads them a villager's death no longer matters, unless `keep_alive` names them.
- **`"keep_alive": ["healer"]`** on the contract, beside `objectives`, names selectors whose villagers have to live until the reward, whether or not they are led anywhere. Someone from another village has to be met by an objective on every path to the reward, or the file is refused. An ordinary optional escort need not be mandatory. A reward waits while a required villager is unknown or a confirmed life/death check is pending; unloading a previously identified villager is not death.
- **Land that isn't loaded is no death.** The villager is saved with its land like any other, and the contract keeps the place where they were last seen, so the mark leads the player back there. No land is loaded or made for an escort: nobody walks while nobody is near.
- **The player's death** ends nothing. The villager stays where they are.
- **Gone without a death.** If the land around the last seen place is loaded and the villager still isn't there for a minute, for example after a crash between two saves, the contract ends without fault: no pay, no score, no failure, and nobody else in their place.
- **Score.** The optional weight `per_escort` counts finished escorts. Without it the score rule reads as before.

A contract can have up to eight such villagers.

## What is saved

- **Resolved once.** Places and villagers are picked when the contract is offered and saved with it. A villager who lives in land that isn't loaded yet is bound by UUID when that land loads, once. In a quest one selector is one villager, whichever objective meets it first. No objective, unload, reload or restart picks again, and a missing villager is never replaced.
- **Escorts.** For each villager who has to live: who it is, where they were last seen, whether they walk, wait or fell behind, and since when they are missing. News for a player who was away stays in the quests file until it is told.
- **Objective state.** Each objective saves its state (waiting, open, done, failed, closed) and since when. A settled objective never changes again, so nothing is replayed after a restart. A saved state that couldn't have come about is refused.
- **Groups.** Each member has a UUID that follows from the contract, the objective and a number. A try that was interrupted finds the ones already there and never adds more. Who was defeated is saved, so nobody has to be beaten twice after a restart.
- **Plain contracts.** They are saved and scored exactly as before. Contracts accepted before this version load and go on.
- **Two files.** Plain contracts and their scores stay in `dynamiccontracts_instances.dat`, in the form that v0.1.0-beta.4 writes and reads (schema 2), whatever else goes on. Quests and their scores are in `dynamiccontracts_quests.dat`, which appears with a world's first quest. No contract ever moves from one file to the other, so they don't depend on being written together.
- **Going back to an older version.** It finds all plain contracts and scores and never opens the quests file, so quests, their scores and the rank earned with them are away until the newer version is back, and then there again. Quest deadlines run on meanwhile. If a player took a job in the older version while a quest was open, the quest waits until that job ends and then goes on by itself; its marked group stays marked.
- **A file that can't be read,** say from a still newer version, is copied to `….unread-1.dat` beside it, with an error in the log, before the game goes on with an empty record in its place. Minecraft alone would write over it. If the copy can't be made either, the server stops with that error and leaves the file alone. Versions up to beta.4 have no such guard, which is why nothing new goes into their file.

## What an end takes away

This holds for every contract, paid, failed or expired, plain or quest.

- Its marked monsters are removed with it. One that stands within 32 blocks of another player stays while that player is there and goes within about a second after they left. Monsters in land that isn't loaded are kept out when that land loads; no land is loaded for it.
- A monster that carries anything the contract didn't give it is never removed, in loaded land or not. That is any other item it wears, holds or carries, and also a saddle, a rider, a lead, an owner or a name of its own. It loses the contract's mark and name and lives on as an ordinary monster. What it wears or holds then always drops whole when it dies.
- Its parcels and proofs disappear from the player's bag. One that was dropped or put into a chest does nothing any more, and disappears once it is back in a bag.

A villager who was led gets back their own will and stays where they are; the mod never removes one, and puts no mark on them. Otherwise only what carries the contract's own mark is touched. The cap that keeps the undead from burning is all a contract gives a monster, and it is marked too. Caps from before this version have no mark, so nobody can tell whose they are: those monsters stay as ordinary ones. Marked monsters don't pick anything up. A group that a choice left behind goes when the contract ends.

## Plan

Small pull requests, each with its own tests, in this order. Contracts and roles that exist today keep playing as they do.

| | Pull request | Depends on |
| --- | --- | --- |
| 1 | Named objectives (#11) | |
| 2 | Several encounters in one contract, and cleanup (#12) | 1 |
| 3 | Escorts and people who have to live (this one) | 2 |
| 4 | Rescue Contracts | 3 |
| 5 | Marks for several open objectives | 1 and #10 (Xaero waypoints) |

**With #10.** Neither has to wait for the other. #10 marks the contract's current step; for a quest that is the first open objective, so after both are merged every quest already has one correct mark. 5 then adds the others. #10's head isn't touched by any of this.

### 4. Rescue Contracts

Data on top of 1 to 3, plus two selectors that any other contract can use.

```json
"title": "Rescue",
"selectors": {
  "issuer":   {"kind": "source"},
  "ruin":     {"kind": "structure", "structures": "#dynamiccontracts:rescue_sites"},
  "stranded": {"kind": "stranded_villager", "at": "ruin"}
},
"objectives": {
  "find":   {"action": "reach",  "target": "ruin", "radius": 32, "description": "Find the stranded villager"},
  "escort": {"action": "escort", "who": "stranded", "target": "issuer", "radius": 8, "after": "find", "description": "Bring them home alive"},
  "pay":    {"action": "reward", "target": "issuer", "after": "escort", "description": "Get paid"}
}
```

**Which structure, and when it is saved.** The world's seed fixes in which chunks a kind of structure may start. That list can be asked without making land, as village sites are today. From it the selector takes the places in the ring of regions that fits the player's rank, puts them in an order that follows from world, dimension, home region, rank and selector, and takes the first that qualifies. The place and its kind are in the offer, are saved when the contract is accepted, and never change after that. The same board shows the same place after a reload or restart.

**What is known without generating land.** A place qualifies only if

- its seeded placement, including the placement's own chance and exclusion rules, says yes;
- the biome there is one in which a structure of the list can start;
- it lies inside the world border;
- no finished look at that place has found it empty.

These looks run beside the server's ticks, inside the same limits as village sites, and each answer is saved once. If no place in the ring qualifies, the contract isn't offered. So a dimension, biome or world without such structures never offers a rescue. If a biome can't be told yet, the place keeps its turn and the board says that jobs are missing, as today.

**What only the visit can tell.** Whether the structure really started: it can still give up on the ground it finds, or another mod can stop it. We don't ask the generator for it ahead of time. That question is what held up the server in the full pack before, and no structure start is confirmed for villages either. Whether there is room for a villager, and whether the way is passable, also show only there.

**When the villager comes to exist.** The UUID is fixed at acceptance: it follows from the contract and the selector. The villager itself is placed when the player who has the contract comes near and the land is loaded and finished by itself. Only then the structure's saved start is read from the loaded chunk. The villager is put on the nearest safe, dry floor inside the structure's own pieces, and the contract saves that it was placed in the same step. If the entity was saved but the contract wasn't, the next try finds that UUID and takes it. If the contract says placed, nobody is ever placed again.

**If it goes wrong.**

| Case | What happens |
| --- | --- |
| No structure started at the place | The contract ends without fault, with a message. The place is remembered as empty and never offered again. |
| No safe floor in the structure | The same. |
| The land isn't loaded yet, or not all of it | The contract waits. Nothing is loaded for it. |
| The villager dies | The contract fails. |
| The villager is gone without a death | The contract ends without fault. |

In none of these cases is another structure or villager taken.

### 5. Marks, rank and score

- **Marks.** One for each open objective with a place, the first on the HUD. A choice shows all its ways until one is taken. An encounter has its place until its group is defeated. An escort shows the villager until met, then the destination, and the villager's last seen place when they stay behind. A settled objective loses its mark at once, and an end in any way removes all of them. Rejoining sends them again from the saved state.
- **Rank** grows with paid contracts, as today. The place of a quest is chosen by the rank at the offer and stays.
- **Score** is counted once, when the contract is paid, from what was done and the promised distance.

### What the tests cover

| Pull request | Unit | In the game |
| --- | --- | --- |
| 1 | every rule of a quest file, each shape to its end, old files, saved states | the first four example quests through clicks and ticks, a save in between |
| 2 | groups by name, old saves | two groups in either order, a restart between them, cleanup after each kind of end, what isn't the contract's stays with its monster on loaded and sleeping land |
| 3 | escort states, one villager for good, news told once, broken files, older saves | a real walk with waiting and falling behind, somebody met elsewhere, death by a blow, a zombie and lightning, with the player on and away, land asleep and awake again, a villager gone without a death, deaths and changes that were called off, roof, ground and two floors at the destination |
| 4 | order of places, saved answers | a real structure on naturally made land, an empty place, no second villager after a restart |
| 5 | marks for each state | marks after accept, choice, end and rejoin |

Not covered by any of them: a real client, and the full Sickos pack.

## Defaults that John can change

These hold for now. Each is one small change if John wants it otherwise.

1. **Does a failed contract cost anything?** No. No pay and no score, but no rank lost either.
2. **Should a longer or harder way pay more emeralds?** No. Pay is the shortest way, as shown on the board; the rest shows in the score.
3. **How far is a rescue at each rank?** Rank 1 the home region and the eight around it, from rank 2 on exactly the ring with the rank's number, as for couriers.
4. **What if the structure isn't there, or has no place for the villager?** The contract ends without fault and without pay, and the place isn't offered again.
5. **Does a villager who turns into a zombie count as dead, even if the player could cure them?** Yes.
6. **Which structures count for a rescue?** To start: those above ground that a player can walk out of with a villager, such as pillager outposts, desert and jungle temples, igloos and swamp huts. It is a tag, so a pack can change it.
