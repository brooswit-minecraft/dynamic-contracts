bump: minor

### Added
- **Contracts can be quests of named objectives.** In place of a list of steps a contract file can name its objectives and say what each one waits for. Objectives can be open side by side in any order, be a choice of ways, be extras, run out of time, open another way when one is missed, or fail the contract.
- A contract can now fail, with the reason in its data. A failed contract gives no pay, score or rank, and the player can accept another at once.
- `docs/quests.md` describes how to write a quest and what is saved.

### Changed
- Contract files with `steps` work, pay, score and save as before. No bundled contract is a quest yet.
- Quests and their scores are saved in a file of their own. After going back to an older version of this mod all other jobs and scores are still there, and the quests are back with the newer version.
- A contract save that this version can't read is copied before anything is written over it.
