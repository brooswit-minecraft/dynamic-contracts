bump: minor

### Added
- **A quest can have you escort a villager.** The new `escort` objective names who is led and where to. Interact with them and they walk after you, interact again and they wait. They walk by themselves, wait if you get too far ahead, and are never teleported or replaced by somebody else.
- If the villager dies, the contract fails. A death that another mod prevents doesn't count. If that happens while you are away, you are told when you join again. Land that isn't loaded doesn't count as a death, and none is loaded for an escort.
- You arrive when both of you are at the destination, on the same floor. The optional `height` says how far above or below it is still near enough.
- `keep_alive` names villagers who have to live until the end, led or not, and `per_escort` gives score for each finished escort.
- A remote `keep_alive` villager must be met on every successful route, and payout waits for any unresolved required-villager death check.
