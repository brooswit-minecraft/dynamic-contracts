# Dynamic Contracts

Dynamic Contracts is a data-driven villager contract system for Minecraft 1.21.1 NeoForge. Right-click a Dispatcher or its Dispatch Board to open Contracts. Sneak-right-click participating vanilla professions to open Contracts separately from their ordinary trading screen. The server chooses available offers; accept one to follow its objective and waypoint.

## Included contract types

- Local courier: collect a sealed parcel and deliver it to a nearby resolved villager.
- Neighbor and regional courier: travel to predicted village locations and collect/deliver parcels there.
- Supply expedition: deliver rank-scaled oak logs to a possible settlement location and establish a dispatch board and Dispatcher where no village or recorded post already exists.
- Local checkpoint circuit and long-distance race.
- Marked monster group and elite bounty: defeat the group, recover the contract-specific dropped proof, and return to the issuer. If there is no dry ground at the site, the site moves nearer to the way back. If the proof is lost, going back to the site gives one replacement per contract. Not offered in Peaceful.

Rank starts at 1, rises every three completed contracts to 5, and controls available offers, target ranges, cargo, group size and payouts. One contract can be active at a time. Rewards wait for inventory space instead of being thrown onto the ground. Accepted plans are snapshots rather than recreated from the current datapack after reload.

## Scores and leaderboards

Every completed contract awards a server-calculated score independently of emerald payout. The **Leaderboards** tab lists the top ten distinct players' best runs per contract definition, even if the current player is not yet eligible for that offer. Each board shows the score rules, player, score and elapsed time. Rank by highest score, earliest completion, then stable UUID. Repeated legitimate runs can improve a player's best; expired or replayed instances cannot add scores. The data-defined `scoring` object sets positive `base` plus optional `per_100_blocks`, `per_item`, `per_kill`, `per_checkpoint`, `per_rank`, and `per_second_remaining` weights. The accepted plan snapshots scoring and rank; scores use the accepted planned route distance from the issuing provider through non-reward steps (the reward step itself is not travel), actual fulfilled cargo/marked kills/checkpoints, and remaining server time. Later participant binding does not alter the planned score distance. Historic score records without the route snapshot retain their original calculation rather than being rescored. Existing pre-leaderboard completion records migrate with no invented time bonus and UUID labels when historical player names are missing. Scores and completed runs share the same versioned world SavedData.

## Data-driven roles and contracts

Definitions live under `data/<namespace>/dynamic_contracts/contracts/<name>.json`, role assignments under `data/<namespace>/dynamic_contracts/roles/<name>.json`. The bundled definitions are examples. Roles have a visible title, select a registered profession and optionally its existing job-site block, and list namespaced contract IDs. A matched role ID is persisted on the villager. The included Archivist is entirely data-defined: a librarian assigned to a lectern, with its own courier and race offers. Normal right-click keeps vanilla trading, while sneak-right-click opens that role’s named Contracts screen. No Java changes are needed to add roles using registered professions and POIs. Adding a brand-new Minecraft profession/POI registry entry itself still requires a registration implementation. A whole catalog validates before replacing the prior snapshot.

Definitions have rank bounds, base reward, reward per block, deadline ticks, difficulty, named selectors and sequential steps. Selectors: `source`, `local_villager`, `neighbor_village`, `other_village`, `nearby`, `potential_settlement`. Actions: `reach`, `take_parcel`, `give_parcel`, `spawn_encounter`, `defeat_group`, `return_proof`, `resource_turn_in`, `checkpoint`, `place_post`, `reward`. One final reward and one encounter group per plan; custom mechanics require code. Village predictions are prospective placement positions, not a promise that a village generated there. Nearby participants are resolved immediately; distant participants are resolved and persisted by UUID once a real village and qualifying villager are loaded. Arbitrary villagers cannot substitute for the selected recipient. If a predicted village did not generate, ordinary courier visits must find a real village member or expire; only supply expeditions can found a post. Post founding is a minimal Dispatch Board plus Dispatcher, not a generated settlement building.

## Compatibility

This project continues Courier Craft's MIT-licensed history; do not install both mods. The externally presented mod ID is `dynamiccontracts`, but existing dispatcher profession, POI, board, block entity and assets retain `dynamicvehicles` registry IDs. Existing `dynamicvehicles_contracts.dat` and `dynamicvehicles_encounters.dat` are intentionally read under their original names; new contracts use `dynamiccontracts_instances.dat`. Existing `couriercraft-server.toml` and `couriercraft-client.toml` names are retained. This is not a migration of unrelated legacy vehicle or Pathfinder content. Do not remove legacy mods from an existing world without a backup and migration check. Dynamic Immersive Vehicles and Immersive Vehicles are separate projects.

## Build

Java 21, NeoForge 21.1.250, Minecraft 1.21.1. `./gradlew test build` runs unit tests and builds the JAR; `./gradlew runGameTestServer` runs the real game-server regression tests. Test in a disposable profile/world before replacing an existing install.
