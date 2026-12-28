bump: patch

### Changed
- Next-village and regional deliveries lead to village sites: the one spot in each region of the world where its seed allows a village, whether or not one stands there. Rank 1 uses the 8 regions around home, rank 2 only the 16 around those, and so on. Everybody at home in the same region shares one fixed order of these sites per rank and sends couriers to the first one that isn't ocean, the same on every day and after a restart. If a whole ring is ocean, the job isn't offered.
- This is made for worlds started with Dynamic Contracts. At a site without a village in land explored earlier nobody can take the parcel, and the contract expires. Accepted contracts keep their destination and score.

### Fixed
- Boards of rank 2 and above that ran out of time and showed no village jobs beside terrain mods such as FreeTerraForged. Only the biome of a site is looked at now, no village is worked out.
