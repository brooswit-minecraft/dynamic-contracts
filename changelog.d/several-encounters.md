bump: minor

### Added
- **A quest can have several encounters, told apart by name.** Each `spawn_encounter` objective brings a group of its own, with its own kills, proof and one replacement proof. `of` on `defeat_group` and `return_proof` says which group is meant.

### Changed
- When a contract ends, paid, failed or expired, its marked monsters go with it, and so do its parcels and proofs in the player's bag. A monster beside another player stays until that player has left. One that carries anything the contract didn't give it is never removed: it loses the mark and lives on with what it has. No land is loaded for this.
- Marked monsters no longer pick up items.
