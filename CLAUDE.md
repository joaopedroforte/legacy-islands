# Legacy Islands

Minecraft Java mod that replaces overworld generation with a grid of separate, same-sized square
islands surrounded by open sea, inspired by the limited worlds of the old console (Xbox 360
Legacy) editions. Each island samples a different part of the vanilla biome layout, so every
island behaves like a small world of its own. Only the overworld of the "Legacy Islands" world
type is affected; the Nether, the End and every other world type are untouched.

Current version: 1.2.0 for Minecraft 26.3, on Fabric and NeoForge.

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
  worldgen/IslandLayout.java                       island positions, shapes and continentalness
  worldgen/IslandDensityFunction.java              wraps a vanilla noise with per-island offsets
  worldgen/IslandRewriteRule.java                  finds the noises to wrap in a density function tree
  worldgen/IslandCompilerHook.java                 interface added to DensityFunctionCompiler
  worldgen/IslandWorlds.java                       connects a dimension to the island generator
  mixin/ChunkMapMixin.java                         entry hook when a dimension's RandomState is created
  mixin/DensityFunctionCompilerMixin.java          applies the rewrite before compilation
  mixin/RandomStateAccessor.java                   access to RandomState's compiler
  mixin/client/WorldCreationUiStateMixin.java      "Customize" button for the world type
  client/IslandsConfigScreen.java                  settings screen
common/src/main/resources/
  legacy_islands.mixins.json
  assets/legacy_islands/lang/en_us.json
  data/legacy_islands/worldgen/noise_settings/overworld.json   exact copy of vanilla overworld settings
  data/legacy_islands/worldgen/world_preset/islands.json       the world type
  data/minecraft/tags/worldgen/world_preset/normal.json        shows the world type in the selector
fabric/     entry point, built-in data/asset pack, Mod Menu integration, fabric.mod.json
neoforge/   entry point, config screen registration, META-INF/neoforge.mods.toml
```

Both loader subprojects add `common/src/main/java` and `common/src/main/resources` as source
directories; there is no separate common jar.

## How generation works

### World type

`legacy_islands:islands` is a world preset whose overworld uses the vanilla `noise` generator with
the vanilla `multi_noise` overworld biome source, but with noise settings `legacy_islands:overworld`.
Those settings are a byte-for-byte copy of the vanilla overworld settings. The settings key is the
only marker the mod uses to recognise an island dimension. Because the vanilla generator and biome
source are kept, all vanilla and modded biomes, structures, features, carvers, aquifers and surface
rules run normally. The preset is added to the `minecraft:normal` world preset tag so it appears
under World Type, with the name from `generator.legacy_islands.islands`. Dedicated servers use
`level-type=legacy_islands:islands`.

### Hook chain

1. `ChunkMapMixin` wraps the `RandomState.create(...)` call in the `ChunkMap` constructor (MixinExtras
   `@WrapOperation`), which runs once per dimension before anything is generated. After the
   original call it passes the new `RandomState`, the chunk generator, the level storage and the
   seed to `IslandWorlds.install`.
2. `IslandWorlds.install` returns immediately unless the generator is a `NoiseBasedChunkGenerator`
   whose settings are `legacy_islands:overworld`. Otherwise it loads the world's settings, builds an
   `IslandLayout(seed, settings)` and sets an `IslandRewriteRule` on the `RandomState`'s
   `DensityFunctionCompiler` (through `RandomStateAccessor` and the `IslandCompilerHook` interface).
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
| `continentalness`            | CONTINENTS | sampled with the island offset, then reshaped by `IslandLayout.continentalness` |
| `temperature`, `vegetation`  | CLIMATE    | island offset on the island side, separate random sea offset in open water |
| `erosion`, `ridge`           | TERRAIN    | always the island offset |

Everything else (caves, ores, aquifer noises, additions by other mods) is left unchanged.

### IslandDensityFunction

A record `(input, layout, mode)`. Its sampler finds the owning island of each column and offsets the
X/Z coordinates by that island's climate shift (packed as two ints in a long). For volume sampling,
if every column shares one shift it samples the whole volume at once with a shifted
`DensityVolume`; otherwise it falls back to per-point sampling. In CONTINENTS mode it also samples
the unshifted noise into a scoped buffer and combines both via `IslandLayout.continentalness`.
`range()` for CONTINENTS is `[min(input min, SEA_MIN), LAND_MAX]`. It has no codec (created at
runtime only; `codec()` throws).

### IslandLayout

All islands are axis-aligned squares of the same size, one per cell of an endless grid. Positions
are pure functions of the seed and cell coordinates, so nothing is stored and any query is O(1).

- `halfSize = islandSizeChunks * 8` blocks; `roughness = coastRoughness / 100`.
- `footprint = halfSize * (1 + roughness)` is the largest half width once the edge wobble is applied;
  the smallest is `halfSize * (1 - roughness)`.
- Each island centre is its cell centre (`cell * spacing`) plus a random nudge in `[-jitter, jitter]`
  per axis (SplitMix64 hash of seed, cell and a salt). The island in cell (0, 0) is never nudged, so
  it sits at the world origin and the vanilla spawn search lands on it.
- `jitter` and `spacing` are solved so the water between two neighbours always lies within
  `[minDistance, maxDistance]` even in the worst case:
  `jitter = max(0, (max - min - 2 * wobble) / 4)` with `wobble = footprint - smallest half width`,
  and `spacing = min + 2 * footprint + 2 * jitter`. As a consequence the real gaps cluster in the
  lower part of the range (defaults measured 156 to 216 blocks for a 150 to 300 setting).
- `ownerAt(x, z)` checks the 3x3 cells around the nearest cell and returns the island with the
  smallest Chebyshev distance (`max(|dx|, |dz|)`). The last island is cached in a volatile field
  because neighbouring queries almost always hit the same one.
- `edgeDistance` = coast half size at that point minus the Chebyshev distance from the centre
  (positive inside). The coast half size is
  `halfSize * (1 + roughness * (0.55 * broad + 0.3 * bays + 0.15 * detail))`, three simplex noise
  octaves (local scales 1.5 and 5.0, plus a fixed 24-block detail) with per-island noise offsets.
- Each island has two climate shifts in `[-1,000,000, 1,000,000]`: one for the island, one for the
  sea around it. `isIslandSide` is true within `ramp` blocks outside the coast.
- `continentalness(x, z, owner, shifted, global)`:
  - Open sea: `global` remapped from `[-1.05, 0.6]` to `[SEA_MIN -1.0, SEA_MAX -0.3]`, so the sea floor
    stays continuous but land can never rise between islands.
  - Inside an island: `shifted` remapped from `[-0.8, 0.8]` to `[LAND_MIN -0.1, LAND_MAX 0.8]`,
    blended up from `SHORE -0.12` (vanilla beach level) over `inland` blocks.
  - Just outside: a steep slope from `SHORE` down to the sea value over `ramp` blocks.
  - Vanilla mushroom fields (global below -1.05) are allowed in open sea but fade in only between
    `border` and `2 * border` from any coast (`border = minDistance / 2`), so they never connect to
    an island.
- `ramp = clamp(halfSize * 0.08, 12, max(4, border))`, `inland = clamp(halfSize * 0.05, 6, 64)`.

## Settings

`IslandSettings` is a plain class with public fields, serialized with Gson:

| Field              | Default | Range           | Meaning |
|--------------------|---------|-----------------|---------|
| `configVersion`    | 3       | -               | format version; older global configs are reset to defaults once |
| `islandSizeChunks` | 10      | 1 to 1024       | width of every island in chunks |
| `minDistance`      | 150     | 16 to 16384     | minimum open water between neighbours, in blocks |
| `maxDistance`      | 300     | min to 16384    | maximum open water between neighbours, in blocks |
| `coastRoughness`   | 4       | 0 to 20         | edge wobble as a percentage of half the island width |

- Global config: `config/legacy_islands.json`, loaded by each loader's entry point through
  `LegacyIslandsConfig.init(configDir)` and written back so new options appear. `get()` returns a copy.
- Per-world copy: `<world>/legacy_islands.json`. A new world copies the global config into its folder;
  an existing world always reads its own copy (`read(file, false)`, never reset), so changing the
  global config never alters existing worlds. Unknown fields are ignored and missing ones take
  defaults, which means worlds created before 1.2.0 (old field names) generate new chunks with the
  1.2.0 defaults.
- `sanitize()` clamps every value, so a hand-edited file cannot break generation.

`IslandsConfigScreen` edits a working copy with label + number field rows in two sections
(Islands: size, edge roughness; Distance: min, max), with Done (validates and saves), Reset
Defaults and Cancel. Invalid fields are shown in red and disable Done. It is opened from:

- the "Customize" button when the Legacy Islands world type is selected
  (`WorldCreationUiStateMixin` returns a `PresetEditor` from `getPresetEditor`),
- Mod Menu on Fabric (`ModMenuIntegration`),
- the Mods list Config button on NeoForge (`IConfigScreenFactory` in `LegacyIslandsNeoForgeClient`).

Translations live in `assets/legacy_islands/lang/en_us.json` (keys `legacy_islands.config.*`).

## Loader specifics

- Fabric: `LegacyIslandsFabric` only initialises the config. Without Fabric API, Fabric Loader does
  not load a mod's `data` and `assets`, so `PackRepositoryMixin` (`@ModifyArg` on the
  `ImmutableSet.copyOf` in the `PackRepository` constructor) appends `ModPackSource`, a required,
  always-enabled built-in pack built from the mod jar root (it picks the root containing `data` in
  dev environments). That pack supplies the world preset, the noise settings, the preset tag and
  the translations. Extra mixin config: `legacy_islands.fabric.mixins.json`. `fabric.mod.json` uses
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
find the spawn with `NoiseSpawnFinder`, render continentalness/biome/height images, and measure
island widths and gaps. Keep such programs out of the repository. In-game testing needs a dev
client or server run (accepting the EULA is the owner's decision).
