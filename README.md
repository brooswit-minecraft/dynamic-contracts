# Dynamic Contracts

Dynamic Contracts is a data-driven villager contract system for Minecraft 1.21.1 NeoForge. Right-click a Dispatcher or its Dispatch Board to open Contracts. Sneak-right-click participating vanilla professions to open Contracts separately from their ordinary trading screen. The server chooses available offers; accept one to follow its objective and waypoint.

## Included contract types

- Local courier: collect a sealed parcel and deliver it to a nearby resolved villager.
- Neighbor and regional courier: travel to village sites and collect/deliver parcels there. A courier's rank sets how far out they lie; see [Village sites](#village-sites).
- Supply expedition: deliver rank-scaled oak logs to a possible settlement location and establish a dispatch board and Dispatcher where no village or post already exists.
- Local checkpoint circuit and long-distance race.
- Marked monster group and elite bounty: defeat the group, recover the contract-specific dropped proof, and return to the issuer. If there is no dry ground at the site, the site moves nearer to the way back. If the proof is lost, going back to the site gives one replacement per contract. Not offered in Peaceful.

Rank starts at 1, rises every three completed contracts to 5, and controls available offers, target ranges, cargo, group size and payouts. One contract can be active at a time. Rewards wait for inventory space instead of being thrown onto the ground. Accepted plans are snapshots rather than recreated from the current datapack after reload.

## Scores and leaderboards

Every completed contract awards a server-calculated score independently of emerald payout. The **Leaderboards** tab lists the top ten distinct players' best runs per contract definition, even if the current player is not yet eligible for that offer. Each board shows the score rules, player, score and elapsed time. Rank by highest score, earliest completion, then stable UUID. Repeated legitimate runs can improve a player's best; expired or replayed instances cannot add scores. The data-defined `scoring` object sets positive `base` plus optional `per_100_blocks`, `per_item`, `per_kill`, `per_checkpoint`, `per_rank`, and `per_second_remaining` weights. The accepted plan snapshots scoring and rank; scores use the accepted planned route distance from the issuing provider through non-reward steps (the reward step itself is not travel), actual fulfilled cargo/marked kills/checkpoints, and remaining server time. Later participant binding does not alter the planned score distance. Historic score records without the route snapshot retain their original calculation rather than being rescored. Existing pre-leaderboard completion records migrate with no invented time bonus and UUID labels when historical player names are missing. Scores and completed runs share the same versioned world SavedData.

## Data-driven roles and contracts

Definitions live under `data/<namespace>/dynamic_contracts/contracts/<name>.json`, role assignments under `data/<namespace>/dynamic_contracts/roles/<name>.json`. The bundled definitions are examples. Roles have a visible title, select a registered profession and optionally its existing job-site block, and list namespaced contract IDs. A matched role ID is persisted on the villager. The included Archivist is entirely data-defined: a librarian assigned to a lectern, with its own courier and race offers. Normal right-click keeps vanilla trading, while sneak-right-click opens that role’s named Contracts screen. No Java changes are needed to add roles using registered professions and POIs. Adding a brand-new Minecraft profession/POI registry entry itself still requires a registration implementation. A whole catalog validates before replacing the prior snapshot.

Definitions have rank bounds, base reward, reward per block, deadline ticks, difficulty, named selectors and sequential steps. Selectors: `source`, `local_villager`, `neighbor_village`, `other_village`, `nearby`, `potential_settlement`. Actions: `reach`, `take_parcel`, `give_parcel`, `spawn_encounter`, `defeat_group`, `return_proof`, `resource_turn_in`, `checkpoint`, `place_post`, `reward`. One final reward and one encounter group per plan; custom mechanics require code. `neighbor_village` and `other_village` pick a village site by the player's rank; their `min_distance` and `max_distance` don't apply, see below. `potential_settlement` positions are prospective. Nearby participants are resolved immediately; distant participants are resolved and persisted by UUID once a real village and qualifying villager are loaded. Arbitrary villagers cannot substitute for the selected recipient. Among contracts, only supply expeditions can found a post; new land brings its own, see below. Post founding is a minimal Dispatch Board plus Dispatcher, not a generated settlement building.

## Village sites

Minecraft divides a world into regions (34 by 34 chunks for villages, unless a datapack changes it) and its seed picks one chunk in each where a village may stand. That spot is a village site, whether or not a village ever generates there. Destinations of `neighbor_village` and `other_village` are such sites:

- **Ring:** at rank *n* only the regions exactly *n* regions away from home count: 8 at rank 1, 16 at rank 2, 8*n* in general. Never a nearer or a farther one. The bundled neighbor courier starts at rank 2 and the regional courier at rank 3.
- **Order:** all villagers and boards at home in the same region share one fixed order of the sites in a ring. It follows from the world, the dimension, that region and the rank, not from who asks or from the day. The destination is the first site in that order that isn't ocean, so everybody in a region sends couriers of one rank along the same route, at every opening, on every day and after a restart. Another region or rank has its own order. Home is the workplace, or for a villager without one the spot where it was first asked.
- **Ocean:** only the biome at the site is asked. Nothing is generated or loaded for it, and whether a village stands there plays no part. The first answer for a site is saved with the world and never changes.
- **None:** if every site of the ring is ocean, the contract isn't offered.

The look at the biomes runs beside the server's ticks, and a known board opens at once. A board nobody asked before says that it is looking and opens when it is done. At most 64 sites are looked at or wait at a time, 4 of them for one board; others wait their turn. A board that isn't done after ten seconds opens with the jobs that are certain, or not at all if none is, and a message says so; opening it again goes on. If the world generator fails to tell a site's biome, no other site takes its place: the message says that jobs are missing, and the next opening looks at the same site again. What a player who left was waiting for is dropped unless somebody else waits for it, and the search ends with the server.

### Posts at empty sites

When the game makes the land at a village site that isn't ocean and no village starts there, it also places a Dispatch Board with a bell on top and one ordinary villager beside it. The villager takes the job at the board by itself, as any villager does, and then receives parcels and offers contracts. Opening a board makes no land, so the post appears when somebody first comes near.

- **Place:** the dry, natural ground nearest to the middle of the site, in the open, clear of other buildings. Everything stays inside the site's own chunk, so land beside it that was made earlier is never changed. Where the chunk has no such ground, as in a lake or river, the post stands on a footing of three by three oak planks level with the water. Only a chunk with no safe place at all, such as one full of lava or of another building, stays without a post; the game's log names it, and a parcel can't be delivered there.
- **Once:** the post is part of making the land and is saved with it. It is placed whole or not at all: if one block or the villager is refused, what was placed already is taken back. A reload or restart never adds a second one, and a post that is lost doesn't come back. The villager has no special protection: at night it is as much at risk as any other.
- **Villages:** a site where a village starts gets nothing, and no village is changed.
- **Supply expeditions:** a post counts as an existing one, so no expedition is offered to it. If the land is made only after such a contract was accepted, the logs are taken and paid as at a village, and nothing more is built.

**Made for new worlds.** Install Dynamic Contracts when the world is started. A parcel needs a living villager at its destination. Land that was explored before gets no posts: at a site there without a village nobody can take the parcel, there is no message, and the contract expires without pay or score. The same goes for a world type that makes no features, such as the usual superflat one. Existing saves aren't changed. Contracts accepted before this rule keep their destinations and their scores.

## Compatibility

This project continues Courier Craft's MIT-licensed history; do not install both mods. The externally presented mod ID is `dynamiccontracts`, but existing dispatcher profession, POI, board, block entity and assets retain `dynamicvehicles` registry IDs. Existing `dynamicvehicles_contracts.dat` and `dynamicvehicles_encounters.dat` are intentionally read under their original names; new contracts use `dynamiccontracts_instances.dat`. Existing `couriercraft-server.toml` and `couriercraft-client.toml` names are retained. This is not a migration of unrelated legacy vehicle or Pathfinder content. Do not remove legacy mods from an existing world without a backup and migration check. Dynamic Immersive Vehicles and Immersive Vehicles are separate projects.

## Build

Java 21, NeoForge 21.1.250, Minecraft 1.21.1. `./gradlew test build` runs unit tests and builds the JAR; `./gradlew runGameTestServer` runs the real game-server regression tests. Test in a disposable profile/world before replacing an existing install.
