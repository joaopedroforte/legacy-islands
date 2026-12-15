# Legacy Islands

Legacy Islands replaces the overworld terrain with an endless ocean scattered with islands. Inspired by the limited worlds of the old console editions, each island is its own little world, cut off from the rest by open water.

## Features

- **An ocean world.** The overworld becomes a sea of separate islands, scattered at random. Most islands are compact; others stretch into longer or bent shapes. Islands never touch each other, and the next one is usually a short trip across open water.
- **Natural coastlines.** Islands have irregular outlines with rounded corners, headlands, coves and small rocks, instead of straight edges. How natural they look can be adjusted.
- **Islets.** Small islets are scattered through the open sea between the main islands, so there is always something on the horizon.
- **Every island is unique.** Biomes are rolled independently for each island, so neighbouring islands can look and feel completely different.
- **One continuous sea.** The ocean between the islands flows naturally from one region to the next, with no visible borders between the waters of different islands.
- **A fair start.** Players always begin on land, on the island at the centre of the world.
- **Vanilla content intact.** All vanilla biomes and structures keep generating. The Nether and the End are not changed.
- **Every new world.** All newly created worlds become islands, whatever world type is picked, as long as it uses regular terrain (superflat and debug worlds stay as they are). Worlds that already existed before the mod was installed keep generating as before.
- **Mod friendly.** Biomes and structures added by other mods or datapacks keep working, and so do world types and terrain datapacks that build on the regular overworld terrain.
- **Server-side.** Only the server, or the host in singleplayer, needs the mod installed. Players joining do not need it.
- **Configurable.** Island pieces, island shapes and how often each one appears, terrain height, coasts, islets, the amount of land and more can be changed from an in-game settings screen or from the config file.
- **Lightweight.** No dependencies and no extra libraries. Built to keep world generation fast.

## Usage

### Singleplayer

Create a new world as usual; it is made of islands. Use the **Customize** button next to the world type on the **World** tab to adjust the island settings before the world is created.

### Dedicated server

Install the mod on the server before the world is generated. Any world created from then on is made of islands. Settings for new worlds are read from `config/legacy_islands.json`.

### Settings

The settings screen is available from:

- the **Customize** button on the world creation screen,
- **Mod Menu** on Fabric (optional, not required to run the mod),
- the **Mods** list on NeoForge.

A world remembers the settings it was created with, so changing them later only affects new worlds.

## Supported versions

| Loader   | Minecraft |
|----------|-----------|
| Fabric   | 26.3      |
| NeoForge | 26.3      |

The Fabric version does not need Fabric API.

## Building

Requires Java 25.

```
./gradlew build
```

The finished jars are placed in `fabric/build/libs` and `neoforge/build/libs`.

## License

Released under the MIT License. See [LICENSE](LICENSE).
