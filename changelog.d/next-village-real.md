bump: patch

### Fixed
- The search for next-village and regional destinations doesn't hold up the server. A board nobody opened before may take a moment to open, and says so if it couldn't check every destination within ten seconds. The search looks at a limited number of places at a time, drops those nobody waits for any more, and ends with the server. Accepted contracts keep their target.
