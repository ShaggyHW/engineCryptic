# navpath

The route planner the web walker plans on. The launcher runs one copy per machine on localhost.

The source is ShaggyHW's navpathService (https://github.com/ShaggyHW/navpathService), vendored at
commit 2d4f35591627aa7f87baac33ba0b636e99a27832 (2026-12-04). The upstream repository has no licence;
we build it, ship it to players and keep its source here, in this public repository, with its author's permission.

Our changes on top of upstream:
- `rust/navpath-core/src/snapshot/reader.rs`: the memory-map advice and locking calls are Unix-only
  in memmap2, so they are compiled on Unix only. On Windows the snapshot reads without them.
- `.cargo/config.toml` targets x86-64-v3 instead of the build host's CPU.
- No `rust-toolchain.toml`: it builds on stable Rust.
- `/route` and `/route_area` name every macro, global teleport and fairy ring action with a `macro`
  block (`{"kind", "id"}`), and take `exclude_macros` (a list of those) to route around them. Excluding
  requests skip the route and sub-path caches and build their own profile artifacts. Origin-gated
  teleports carry the same `macro` block, and their anchored hops are kept when a request excludes macros.

`worldReachableTiles.db` is upstream's map at the commit in `UPSTREAM`, kept unchanged here. To take a newer upstream
map, replace the file and the commit together.

`added/` holds areas upstream's map lacks entirely, one CSV per area in the map's `tiles` columns, generated from the
game cache with `./gradlew :client-plugin-engine:navpathTiles -Pseed=x,y,plane -Pout=navpath/added/<area>.csv` (the
engine's own collision, whose move bits are the map's direction bits). CI adds them to its copy of the map before
shipping it; a tile upstream already has keeps upstream's row. `NavpathTilesTest` checks the generator against an area
upstream maps and each added area against the cache. Once upstream maps an area, delete its file.
- `tzekhaar-front.csv`: the TzekHaar Front, from the War's Retreat portal's landing to TzKal-Zuk.

`dangerAreas.txt` is upstream's danger areas. The service builds it in and uses it when no file sits beside the
graph, which is how the launcher runs it.
