package com.legacyislands.worldgen;

import com.legacyislands.LegacyIslands;
import com.legacyislands.config.IslandSettings;
import com.legacyislands.config.LegacyIslandsConfig;
import com.legacyislands.mixin.RandomStateAccessor;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * Connects a world to the island generator. Called once per dimension when its chunk map is created.
 */
public final class IslandWorlds {
	/** Name of the file inside the world folder that stores the settings the world was created with. */
	private static final String WORLD_SETTINGS_FILE = "legacy_islands.json";

	private IslandWorlds() {
	}

	public static void install(RandomState randomState, ChunkGenerator generator, ServerLevel level,
		LevelStorageSource.LevelStorageAccess storage, long seed) {
		// Only noise based terrain can be turned into islands. Flat, debug and custom generators from
		// other mods are left alone.
		if (!(generator instanceof NoiseBasedChunkGenerator noiseGenerator)) {
			return;
		}
		// Worlds made with the old Legacy Islands world type are recognised by their noise settings.
		boolean islandWorldType = noiseGenerator.generatorSettings().is(LegacyIslands.ISLAND_NOISE_SETTINGS);
		if (!islandWorldType && !level.dimension().equals(Level.OVERWORLD)) {
			return;
		}

		Path file = storage.getLevelPath(LevelResource.ROOT).resolve(WORLD_SETTINGS_FILE);
		if (!islandWorldType && !Files.isRegularFile(file) && hasSavedChunks(storage.getDimensionPath(level.dimension()))) {
			// The world already has terrain that was made without the mod. Turning it into islands
			// now would cut through it, so it keeps generating as before.
			LegacyIslands.LOGGER.info("Existing world created without Legacy Islands, island generation stays off");
			return;
		}

		IslandSettings settings = loadWorldSettings(file);
		IslandLayout layout = new IslandLayout(seed, settings);
		// Every density function this world compiles from now on goes through the island rewrite.
		// Nothing has been compiled yet at this point, so terrain, biomes, aquifers and the spawn
		// search all see the same islands.
		IslandCompilerHook compiler = (IslandCompilerHook) ((RandomStateAccessor) (Object) randomState).legacyIslands$getCompiler();
		compiler.legacyIslands$setRewriteRule(new IslandRewriteRule(layout, noiseGenerator.generatorSettings().value().noiseRouter()));
		LegacyIslands.LOGGER.info("Island generation enabled for this world");
	}

	/**
	 * New worlds copy the global config into their own folder. Existing worlds always reuse their
	 * stored copy, so changing the config later never creates seams in worlds that already exist.
	 */
	private static IslandSettings loadWorldSettings(Path file) {
		if (Files.isRegularFile(file)) {
			return IslandSettings.read(file, false);
		}
		IslandSettings settings = LegacyIslandsConfig.get();
		settings.write(file);
		return settings;
	}

	/** True when the dimension already stores generated chunks. */
	private static boolean hasSavedChunks(Path dimension) {
		Path regions = dimension.resolve("region");
		if (!Files.isDirectory(regions)) {
			return false;
		}
		try (DirectoryStream<Path> files = Files.newDirectoryStream(regions, "*.mca")) {
			for (Path region : files) {
				if (Files.size(region) > 0) {
					return true;
				}
			}
		} catch (IOException e) {
			// When in doubt, protect the existing world.
			LegacyIslands.LOGGER.warn("Could not read {}", regions, e);
			return true;
		}
		return false;
	}
}
