# Legacy Islands

Minecraft Java mod that replaces overworld generation with randomly scattered islands laid out on a
grid of square cells in an endless ocean, inspired by the limited worlds of the old console (Xbox
360 Legacy) editions. Islands have natural coastlines (bent sides, rounded corners, headlands and
bays) rather than square edges. Each island samples a different part of the vanilla biome layout, so every
island behaves like a small world of its own, while the ocean between them is one continuous
vanilla sea. Small islets are scattered in the open sea cells between the main islands. Every newly
created world becomes islands, whatever world type is picked, as long as its overworld uses the
noise based generator; the Nether, the End, superflat and debug worlds are untouched, and worlds
that already had terrain before the mod was installed keep generating as before.

Current version: 1.6.0 for Minecraft 26.3, on Fabric and NeoForge (latest GitHub release: v1.6.0).
Repository: `github.com/joaopedroforte/legacy-islands`, default branch `main`.

## Project rules

- Everything in the repository (code, comments, commits, PRs, releases, README) is in English.
- All git and GitHub activity uses the owner's account (`joaopedroforte`). Do not add Claude
  attribution anywhere: no `Co-Authored-By` lines, no "Generated with Claude Code" footers.
- README: describe features vaguely, without exposing numeric values, and without emojis.
- Code: readable, short comments, no emojis, tabs for indentation.
- No external libraries or dependencies. Fabric does not need Fabric API; Mod Menu is optional
  (compile-only).
- Server-side only: clients joining a server do not need the mod. Client code (settings screen,
  world creation hook) must only load on the client.
- Generation must stay fast and compatible with biome and structure mods and datapacks.
- Must stay fully compatible with the owner's Sky Archipelago mod
  (`github.com/joaopedroforte/sky-archipelago`), which adds floating islands above the ground. It
  hooks the same `RandomState.create` call (both `@WrapOperation`s chain), applies its own rule at
  `DensityFunctionCompiler.getSampler` before ours, and wraps its islands in `IslandWorldFunction`,
  which hides them from rewrite rules that are not Minecraft's. It references no class of this mod.
  Keep the hook points, keep `IslandRewriteRule` a rule that only descends through
  `rewriteChildren`, and verify changes with the combined harness (see Verifying changes).
- Work on a branch, open a PR to `main`; the owner decides when to merge and release.

## Toolchain

- Minecraft 26.3 (unobfuscated, Mojang names), Java 25, Gradle 9.9.3 wrapper.
- Fabric: Loader 0.20.1, Loom 1.19.7 (`net.fabricmc.fabric-loom`), Mod Menu 21.0.2 from the
  Modrinth maven (compile-only).
- NeoForge: 26.3.0.119 with ModDevGradle 2.0.150.
- Versions live in `gradle.properties` (`mod_version`, `minecraft_version`, ...).

Build both jars with `./gradlew build`. Output: `fabric/build/libs/legacy-islands-fabric-<version>+26.3.jar`
and `neoforge/build/libs/legacy-islands-neoforge-<version>+26.3.jar`. Run a dev client with
`./gradlew :fabric:runClient` or `./gradlew :neoforge:runClient`. There are no automated tests in
the repository.

## Layout

```
build.gradle, settings.gradle, gradle.properties   shared Gradle setup (subprojects fabric, neoforge)
common/src/main/java/com/legacyislands/            shared code, compiled into both loaders
  LegacyIslands.java                               ids, logger, registry keys
  config/IslandSettings.java                       all options, JSON read/write, validation
  config/LegacyIslandsConfig.java                  global config file holder
  worldgen/IslandLayout.java                       piece grid, regions, coast distance, value mixing
  worldgen/IslandDensityFunction.java              wraps a vanilla noise with per-island offsets
  worldgen/IslandRewriteRule.java                  finds the noises to wrap in a density function tree
  worldgen/IslandCompilerHook.java                 interface added to DensityFunctionCompiler
  worldgen/IslandWorlds.java                       connects a dimension to the island generator
  mixin/ChunkMapMixin.java                         entry hook when a dimension's RandomState is created
  mixin/DensityFunctionCompilerMixin.java          applies the rewrite before compilation
  mixin/RandomStateAccessor.java                   access to RandomState's compiler
  mixin/client/WorldCreationUiStateMixin.java      "Customize" button on the world creation screen
  client/IslandsConfigScreen.java                  settings screen
common/src/main/resources/
  legacy_islands.mixins.json
  assets/legacy_islands/lang/en_us.json
  data/legacy_islands/worldgen/noise_settings/overworld.json   kept for worlds of the former world type
fabric/     entry point, built-in data/asset pack, Mod Menu integration, fabric.mod.json
neoforge/   entry point, config screen registration, META-INF/neoforge.mods.toml
```

Both loader subprojects add `common/src/main/java` and `common/src/main/resources` as source
directories; there is no separate common jar.

## How generation works

### Which worlds become islands

There is no world type of its own: the mod changes the overworld of every new world whose
generator is the vanilla `NoiseBasedChunkGenerator` (Default, Large Biomes, Amplified, Single Biome
and presets from datapacks or other mods that use it). The vanilla generator, biome source and
noise settings are kept, so all vanilla and modded biomes, structures, features, carvers, aquifers
and surface rules run normally. Flat, debug and custom generators are skipped. `IslandWorlds.install`
decides per dimension:

- Noise settings `legacy_islands:overworld` (worlds created with the former Legacy Islands world type,
  up to 1.4.0): always islands. Those settings are a byte-for-byte copy of the vanilla overworld
  settings and stay in the mod only so these worlds keep loading. The world preset and its tag were
  removed in 1.5.0; a server with the old `level-type=legacy_islands:islands` falls back to the
  default type with a warning, which also becomes islands.
- Any other dimension than the overworld: untouched.
- Overworld with a `<world>/legacy_islands.json`: islands with the stored settings.
- Overworld without that file: islands (and the global config is copied into the world) only when
  the dimension has no saved chunks yet (`<dimension>/region/*.mca` with data). A world that already
  has terrain made without the mod stays vanilla, and nothing is written, so it never gets seams.
  Read errors count as "has chunks".

### Hook chain

1. `ChunkMapMixin` wraps the `RandomState.create(...)` call in the `ChunkMap` constructor (MixinExtras
   `@WrapOperation`), which runs once per dimension before anything is generated. After the
   original call it passes the new `RandomState`, the chunk generator, the `ServerLevel`, the level
   storage and the seed to `IslandWorlds.install`.
2. `IslandWorlds.install` (also given the `ServerLevel` for its dimension key) returns unless the
   dimension qualifies (see above). Otherwise it loads the world's settings, builds an
   `IslandLayout(seed, settings)` and sets an `IslandRewriteRule(layout, noiseRouter)` on the
   `RandomState`'s `DensityFunctionCompiler` (through `RandomStateAccessor` and the
   `IslandCompilerHook` interface).
3. `DensityFunctionCompilerMixin` uses `@ModifyVariable` at the head of `optimizeAndCompile` to pass
   every density function through the rule before it is compiled. Compiled samplers are cached by
   Minecraft, so each function is rewritten once. Terrain, biomes, aquifers, structures and the
   spawn search all compile through this compiler, so they all see the same islands.

### Rewrite rule

`IslandRewriteRule.rewrite` walks a density function tree with a fresh pass per call (thread safe,
identity memo so shared subtrees are rewritten once). It inlines references, leaves existing
`IslandDensityFunction`s alone and wraps vanilla `NoiseFunction` nodes by noise key:

| Noise                        | Mode       | Behaviour |
|------------------------------|------------|-----------|
| `continentalness`            | CONTINENTS | island offset on land, unshifted in the water, reshaped by `IslandLayout.continentalness` |
| `temperature`, `vegetation`  | CLIMATE    | island offset on land, unshifted in the water, clean switch at the coast (`IslandLayout.climate`) |
| `erosion`                    | EROSION    | island offset on land, fading into the unshifted value under the water (`IslandLayout.erosion`) |
| `ridge`                      | RIDGES     | same as erosion (`IslandLayout.ridges`) |

Everything else (caves, ores, aquifer noises, additions by other mods) is left unchanged.

Compatibility with terrain datapacks: the constructor walks the router slots `continents`,
`temperature`, `vegetation`, `erosion` and `ridges` of the world's noise settings. When a slot uses no
vanilla noise from the table but exactly one other named noise, that noise is wrapped with the slot's
mode as well (a pack that swaps the noise keeps working). A slot built from several custom noises
cannot be shifted safely; it is left alone and a warning is logged. With the vanilla router no
replacement is found, so vanilla worlds generate exactly as without this lookup (checked offline:
identical piece check output). Packs that keep the vanilla noises and only change splines, biomes
or structures (the common case) are covered by the table itself.

### IslandDensityFunction

A record `(input, layout, mode)`. For each column its sampler asks `IslandLayout.spotAt(x, z)` for
a `Spot(owner, edge, blendWidth)`. It samples the input moved by the owner's climate offset where
`usesIsland` is true, the unshifted input where `usesSea` is true (`edge < 0`), and combines the
two with the mode's function. Volume sampling looks at all columns first: a volume entirely on one
island samples once with a shifted `DensityVolume`, a volume entirely at sea samples the plain
input, and mixed (coastal) volumes sample both (shifted per point when several islands are
involved) into a scoped buffer and combine per point. Point and volume sampling give identical
results. `range()` for CONTINENTS is `[min(input min, SEA_MIN), LAND_MAX]`, otherwise the input
range. It has no codec (created at runtime only; `codec()` throws).

### IslandLayout

The ocean is an endless grid of square cells, `cellSize = islandSizeChunks * 16` blocks (160 by
default). Cell 0 is centred on the world origin (`cellOf(b) = floorDiv(b + cellSize / 2, cellSize)`).
A cell is sea or a land piece; pieces that share a side belong to one island. Pieces of different
islands never touch, not even diagonally, so there is always at least one cell of water between
islands. The default distribution was calibrated on a reference grid drawn by the owner: about 13
percent land, roughly half the islands one piece, a third two pieces, the rest 3 to 5 piece shapes
(L, T, plus, squares), and almost every island has a neighbour one cell away (sometimes two).

Regions:

- Cells are grouped in regions of 16 x 16 cells; region 0 is centred on cell 0
  (`regionOf(c) = floorDiv(c + 8, 16)`).
- `scatterIslands(rx, rz)` fills one region on its own, with a `XoroshiroRandomSource` seeded by a
  hash of the world seed and region position. It tries up to `3 * 256` random start cells until the
  land count reaches `cells * landPercent / 100 * (0.8 .. 1.2)` (per-region variation). Each try
  picks a size (weights `onePieceWeight`, `twoPieceWeight`, and `largerWeight` for each size from 3
  up to `maxIslandPieces`; if all are 0 it picks 1) and
  grows a shape from the start cell by adding random side neighbours. Only "free" cells are used
  (the cell and its 8 neighbours are sea), which enforces the one-cell gap inside the region.
- The spawn region (0, 0) first grows an island of `spawnIslandPieces` pieces from cell 0, so the
  vanilla spawn search near the origin always lands on it.
- `buildRegion` scatters the region and its 8 neighbours, then removes every island of the region
  that touches (8-neighbourhood) land of a neighbouring region that outranks it. Rank is a seed
  hash per region; the spawn region has `Long.MAX_VALUE` so its islands are never removed. Each kept
  island gets an `Island(shiftX, shiftZ, landMin, landMax, islet)` with a climate offset in
  `[-1,000,000, 1,000,000]`.
- Every final sea cell rolls an islet in `makeIslet` (own random generator from the cell hash, chance
  `isletPercent`). Width and depth are picked separately in whole chunks between `isletMinChunks`
  and `isletMaxChunks`, limited to the room left after `isletMargin = ceil(2 * (ramp + wobble)) + 2`
  blocks of water on every side of the cell (no islets when less than one chunk fits). The islet is
  placed at a random spot in that room, so it never touches a main island or another islet. Each
  islet is its own `Island` with its own climate offset and `islet = true`.
- Built regions are kept in a `ConcurrentHashMap` (emptied when it reaches 1024 entries) plus a
  volatile last-region shortcut. Everything is a pure function of the seed, so any region can be
  rebuilt at any time and from any thread.

Natural coasts (`coastShape` percent, `s = coastShape / 100`; all of it is off at 0, which gives
exactly the square coasts of 1.5.0, checked offline with identical piece check output):

- Warp: `spotAt` reads the whole grid at `(x, z) + warp * simplex(pos / cellSize)` per axis,
  `warp = halfCell * 0.25 * s`. One low frequency octave only: it bends the straight sides and moves
  neighbouring coasts together, so islet margins stay valid. A shorter octave was tried and
  squeezed the water between coasts to a few blocks (the simplex gradient reaches about 7 per unit).
- Rounded corners: convex corners of a piece (both side neighbours water) get radius
  `cornerRadius = halfCell * 0.8 * s`; islets get `min(cornerRadius, 0.45 * shorter side)` on all
  corners. `signedDistance` gives the true distance to the arc in the corner quadrant and the old
  Chebyshev distance elsewhere; `cornerDistance` adds only the arc on the land side.
- `coastShift` (main islands only, never islets): noise `0.7 * lobes + 0.3 * coves + 0.15`
  (scales `0.6` and `0.22` cell). Positive grows a headland up to `headland = halfCell * 0.5 * s`,
  faded in the water by `1 + edge / middle` (`middle` = raw halfway to the next coast, without the
  wobble), so it is gone exactly where the owner can change. Negative cuts a bay up to
  `bayDepth = halfCell * 0.4 * s`, faded by `1 + edge / bayDepth` (bays only push the coast further
  away, so they may fade sooner). Both keep the distance monotonic. The bias makes islands slightly
  larger than before (real surface land share 12.2 percent instead of 12.0).
- Because bays and corners can make the edge of a land cell water, the land branch (and the islet
  branch when the wobble makes it water) computes `blendWidth` from `nearestOther` (closest other
  island or islet in the 3 x 3 cells) exactly like the water branch; using `terrainBlend` there gave
  a real erosion seam of 0.89.
- The underwater slope is `min(ramp, blendWidth)`, so it steepens where coasts come close and always
  ends before the middle. Without natural coasts the margins already guarantee `blendWidth >= ramp`,
  so nothing changes there.

Coast distance (`spotAt`, at the warped position):

- On a land cell: `edge` = Chebyshev distance to the nearest of the 8 neighbouring sea cells
  (capped at `cellSize`), or the rounded corner arc if closer, plus `coastShift`; owner = that
  cell's island.
- Inside the islet of the current sea cell: `edge` = signed distance to the rounded islet border,
  owner = the islet.
- Otherwise (water): the closest and second closest different islands among the pieces and islets
  of the 3 x 3 cells are found. Owner = closest, `edge` = minus its distance (plus `coastShift` for
  main islands); with nothing nearby the owner is null and `edge = -cellSize`.
  `Spot.blendWidth = min(terrainBlend, (d1 + min(d2, cellSize)) / 2 - wobble)`,
  so the underwater terrain blend always ends halfway to the next coast and the owner can change
  there without a seam (checked: the erosion step where the owner changes scales with distance).
- A coast wobble is added: `wobble * (0.55 * broad + 0.3 * bays + 0.15 * detail)` from one simplex
  noise in world coordinates (scales `1.5 / halfCell`, `5 / halfCell`, `1 / 24`),
  `wobble = halfCell * coastRoughness / 100`. It is continuous across cells and islands.

Mixing (`halfCell = cellSize / 2`, `reach = max(1, halfCell - wobble - 1)`):

- `ramp = min(shoreSlope, reach)`, `inland = min(max(halfCell * 0.05, 6), min(64, halfCell))`,
  `terrainBlend = min(64, reach)`, `border = halfCell`. Every coastal effect ends before the middle
  of a one-cell gap, so the owner can change there without a seam.
- `continentalness(spot, island, global)`: land (`edge >= 0`) uses `island` remapped from
  `[-0.8, 0.8]` to the owner's `[landMin, landMax]`, rising from `SHORE -0.12` over `inland` blocks.
  Main islands: `[LAND_MIN -0.1, -0.1 + 0.9 * islandHeight%]`. Islets: `[ISLET_LAND_MIN 0.05,
  0.05 + 0.75 * isletHeight%]`; the higher floor keeps small islets above the sea.
  Water uses `global` remapped from `[-1.05, 0.6]` to `[SEA_MIN -1.0, SEA_MAX -0.3]` (no land can
  rise between islands), with a steep slope from `SHORE` over `min(ramp, blendWidth)` blocks. Vanilla mushroom
  fields (global below -1.05, only when `mushroomFields` is on) fade in only between `border` and
  `2 * border` from any coast, islets included.
- `climate`: island value on land, unshifted value in the water. All oceans therefore share one
  continuous vanilla climate field, so ocean biomes and water colours have no borders between
  islands (verified: the largest temperature step in open sea and where the owner changes is at
  vanilla level).
- `erosion` / `ridges`: island value on land, blended into the unshifted value over
  `Spot.blendWidth` blocks under the water, which keeps the shore free of cliffs. On islets the
  island value is tamed first: erosion remapped to `[-0.35, 0.4]` (no swamp-flat land at sea level)
  and ridges to `0.3 + 0.3 * |w|` (no river valleys), so islets stay solid land. Both transforms
  are continuous.

## Settings

`IslandSettings` is a plain class with public fields, serialized with Gson:

| Field               | Default | Range        | Meaning |
|---------------------|---------|--------------|---------|
| `configVersion`     | 4       | -            | format version; older global configs are reset to defaults once (new options need no bump) |
| `islandSizeChunks`  | 10      | 1 to 1024    | width of one square piece (grid cell) in chunks |
| `maxIslandPieces`   | 5       | 1 to 16      | largest island in pieces |
| `spawnIslandPieces` | 5       | 1 to 16      | size of the spawn island in pieces |
| `islandHeight`      | 100     | 0 to 100     | how tall island terrain can get, percent of full inland range |
| `coastRoughness`    | 4       | 0 to 20      | coast wobble as a percentage of half the piece width |
| `coastShape`        | 60      | 0 to 100     | natural coasts: warp, rounded corners, headlands and bays (0 = square, as in 1.5.0) |
| `shoreSlope`        | 12      | 2 to 64      | underwater slope width in blocks (wider leaves less room for islets) |
| `onePieceWeight`    | 8       | 0 to 100     | relative chance of one-piece islands |
| `twoPieceWeight`    | 6       | 0 to 100     | relative chance of two-piece islands |
| `largerWeight`      | 1       | 0 to 100     | relative chance of each size from 3 pieces up |
| `landPercent`       | 13      | 1 to 30      | share of grid cells that are land (high values cannot be reached because islands never touch) |
| `mushroomFields`    | true    | on/off       | vanilla mushroom fields in the open sea |
| `isletPercent`      | 30      | 0 to 100     | chance for each open sea cell to hold an islet |
| `isletMinChunks`    | 1       | 1 to 16      | smallest islet side in chunks |
| `isletMaxChunks`    | 5       | min to 16    | largest islet side in chunks (limited by the room in a cell) |
| `isletHeight`       | 25      | 0 to 100     | how tall islet terrain can get, percent of the islet range |

- Global config: `config/legacy_islands.json`, loaded by each loader's entry point through
  `LegacyIslandsConfig.init(configDir)` and written back so new options appear. `get()` returns a copy.
- Per-world copy: `<world>/legacy_islands.json`. A new world copies the global config into its folder;
  an existing world always reads its own copy (`read(file, false)`, never reset), so changing the
  global config never alters existing worlds. Unknown fields are ignored and missing ones take
  defaults, except `coastShape`: a world file without it (made before 1.6.0) reads 0, so older
  worlds keep their square coasts and new chunks match; the global config takes the default.
  Consequences for worlds made by older versions:
  - 1.5.0 worlds: generate exactly as before (square coasts, since their file has no `coastShape`).
  - 1.4.0 worlds of the Legacy Islands world type: unchanged (recognised by their noise settings).
    Default-type worlds that were created while 1.4.0 was installed have chunks but no settings
    file, so they stay vanilla.
  - 1.3.0 worlds: with default values the main islands generate exactly as before (same shape
    generator, slope and heights); only islets are new, so they appear in newly generated chunks
    only and can be cut off where they meet already generated sea.
  - 1.2.0 and older worlds: their saved options no longer exist, so new chunks follow the current
    layout with default values and visible seams against old chunks are expected.
- `sanitize()` clamps every value, so a hand-edited file cannot break generation.

`IslandsConfigScreen` edits a working copy. Options are declared in the `SECTIONS` list (Islands,
Island Shapes, Islets, World); each section has number fields (`IntOption` with a range) and on/off
buttons (`BoolOption`, a `CycleButton.onOffBuilder`). Footer: Done (saves), Reset Defaults and
Cancel. Invalid numbers are shown in red and disable Done. Every option needs a
`legacy_islands.config.<key>` label and a `.tooltip` translation. It is opened from:

- the "Customize" button on the world creation screen, for every world type whose overworld is
  noise based and that has no editor of its own (`WorldCreationUiStateMixin` fills in a
  `PresetEditor` at the return of `getPresetEditor` when vanilla returns none),
- Mod Menu on Fabric (`ModMenuIntegration`),
- the Mods list Config button on NeoForge (`IConfigScreenFactory` in `LegacyIslandsNeoForgeClient`).

Translations live in `assets/legacy_islands/lang/en_us.json` (keys `legacy_islands.config.*`).

## Loader specifics

- Fabric: `LegacyIslandsFabric` only initialises the config. Without Fabric API, Fabric Loader does
  not load a mod's `data` and `assets`, so `PackRepositoryMixin` (`@ModifyArg` on the
  `ImmutableSet.copyOf` in the `PackRepository` constructor) appends `ModPackSource`, a required,
  always-enabled built-in pack built from the mod jar root (it picks the root containing `data` in
  dev environments). That pack supplies the noise settings kept for worlds of the former world
  type and the translations. Extra mixin config: `legacy_islands.fabric.mixins.json`. `fabric.mod.json` uses
  `environment: "*"`.
- NeoForge: `LegacyIslandsNeoForge` (`@Mod`) initialises the config from `FMLPaths.CONFIGDIR` and, on
  the client only, registers the config screen through a separate class so dedicated servers never
  load client code. NeoForge loads data and assets itself. Mixins are declared in
  `META-INF/neoforge.mods.toml`.

## Verifying changes

There is no test suite. Changes to generation have been verified offline with small throwaway
Java programs run against the Minecraft jar and the built classes: create vanilla registries with
`VanillaRegistries.createWorldLookup()`, build a `RandomState` for the overworld settings, run the
router functions through `IslandRewriteRule`, then check that volume and point sampling agree,
find the spawn with `NoiseSpawnFinder`, render maps with real water colours, read the piece grid
back from continentalness at cell centres (land share, island sizes, nearest gaps, no diagonal
contact), and compare the largest climate step in open sea with vanilla to detect seams. For the
real terrain surface, never scan the final density point by point: sample it with
`sampleVolume` in tiles on the vanilla cell grid (4 x 8 x 4 blocks), interpolate the zero crossing
between the 8 block levels and run tiles in parallel (1.44 million columns take about 35 seconds
on 8 cores, within a few blocks of an exact scan). For changes to the islets, also measure the
narrowest water between separate landmasses (label a land mask, grow all components at once)
and test whether a step where the nearest island changes halves when the distance halves (a smooth
gradient) or stays (a real seam). For coast shape changes, also check that setting the option to 0 gives the piece check output of
the previous release, that the narrowest water between different islands (not fragments of the
same island) stays reasonable, and that the largest 1-block erosion step in coastal water is a
smooth gradient (print the values around it). For Sky Archipelago, rebuild its classes and
reproduce its install in a harness inside its package: its rule runs first (at `getSampler`), then
the Legacy Islands rule; the ground must equal Legacy Islands alone. For compatibility, build a router whose
continents slot uses another noise and check that it is wrapped, and that a slot mixing two
noises is not. Test extreme setting combinations by building `IslandLayout`
directly and querying a wide area. Never let a check take the whole machine: run the JVM with `nice -n 10` and
`-XX:ActiveProcessorCount=<half the cores>` (parallel streams and the GC size themselves from it),
and build with `nice -n 10 ./gradlew build --max-workers=<half the cores>`. Keep such programs out
of the repository. In-game testing needs
a dev client or server run (accepting the EULA is the owner's decision); nothing has been tested in
game yet, including the settings screen.

## Current behaviour (default settings, measured offline)

- Main islands: irregular outlines (bent sides, rounded corners, headlands, coves and a few small
  rocks just off the coast); about 12.5 percent of grid cells are land; island sizes in pieces roughly
  1: 50 percent, 2: 33 percent, 3 to 5: 17 percent; about 87 percent of islands have a neighbour one
  cell away, the rest two or three; islands never touch, not even diagonally.
- Islets: in a 4,800 x 4,800 block area around the origin (seed 42) there are 71 main islands and
  about 225 rounded islets of 1 to 5 chunks per side (the land mask counts a few more because rocks
  that break off a coast look like islets); the narrowest water between two different islands is
  18 blocks (30 with square coasts). Islets are almost entirely dry land, at most with a small pond.
- Real terrain surface: about 12 to 13 percent of the area is above sea level, average land height Y 80
  (vanilla Y 76); steepest steps are in the same range as vanilla. Main islands keep vanilla lakes,
  rivers and low wet areas inside them.
- Spawn: on the central island near the origin.
- Worlds: every new noise based overworld becomes islands; existing worlds without the mod's
  settings file stay vanilla. Datapacks that swap a climate noise for a single one of their own
  are wrapped too (checked offline); nothing has been tried with real third-party packs in game.
- Sky Archipelago: with both mods, rewrites applied in game order, the ground equals Legacy Islands
  alone in every tested column; floating islands are lifted clear of that ground by Sky
  Archipelago itself, exactly as with 1.5.0. Not tested in game.
- Seams: open sea climate steps match vanilla; where the nearest island changes, temperature and
  erosion steps are smooth gradients. Volume and point sampling of every wrapped noise agree exactly.
- Ocean biomes: all vanilla ocean types appear in the shared sea climate, wherever the vanilla
  climate puts them.

## Releasing

When the owner asks for a release: merge the PR on GitHub, fast-forward the local branch to
`origin/main`, run `nice -n 10 ./gradlew clean build --max-workers=<half the cores>` (set `JAVA_HOME`
to a Java 25 JDK if none is installed), then create the release with
`gh release create v<version> <fabric jar> <neoforge jar> --title "Legacy Islands <version> for Minecraft 26.3" --notes-file <notes> --target main`
(a short commit hash is rejected as target; use `main` right after the merge). Release notes are in
English, without emojis or attribution, list the changes and both jars, and say what happens to
worlds created with the previous version. Check afterwards that the tag points at the merge commit
and that both jars are attached.
