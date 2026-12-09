package com.legacyislands.worldgen;

import com.legacyislands.LegacyIslands;
import com.legacyislands.config.IslandSettings;
import com.legacyislands.config.LegacyIslandsConfig;
import com.legacyislands.mixin.RandomStateAccessor;
import java.nio.file.Files;
import java.nio.file.Path;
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

	public static void install(RandomState randomState, ChunkGenerator generator, LevelStorageSource.LevelStorageAccess storage, long seed) {
		// Only dimensions that use the Legacy Islands noise settings are affected (the overworld of
		// the Legacy Islands world type). The Nether, the End and other world types stay untouched.
		if (!(generator instanceof NoiseBasedChunkGenerator noiseGenerator)
			|| !noiseGenerator.generatorSettings().is(LegacyIslands.ISLAND_NOISE_SETTINGS)) {
			return;
		}

		IslandSettings settings = loadWorldSettings(storage.getLevelPath(LevelResource.ROOT).resolve(WORLD_SETTINGS_FILE));
		IslandLayout layout = new IslandLayout(seed, settings);
		// Every density function this world compiles from now on goes through the island rewrite.
		// Nothing has been compiled yet at this point, so terrain, biomes, aquifers and the spawn
		// search all see the same islands.
		IslandCompilerHook compiler = (IslandCompilerHook) ((RandomStateAccessor) (Object) randomState).legacyIslands$getCompiler();
		compiler.legacyIslands$setRewriteRule(new IslandRewriteRule(layout));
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
}
