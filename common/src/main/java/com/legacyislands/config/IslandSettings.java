package com.legacyislands.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.legacyislands.LegacyIslands;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Every world generation parameter of the mod.
 *
 * <p>The same class is used for the global config file and for the copy that is stored inside
 * each world folder, so a world keeps the values it was created with even if the global config
 * changes later. Fields are public and mutable to keep JSON serialization and the config screen simple.
 */
public final class IslandSettings {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** Upper limit for any island size, in chunks. Keeps region sizes and memory use reasonable. */
	public static final int MAX_SIZE_CHUNKS = 1024;
	/** Upper limit for the distance between islands, in blocks. */
	public static final int MAX_DISTANCE = 16384;

	// Island sizes, measured in chunks across.
	public int tinyMinChunks = 3;
	public int tinyMaxChunks = 10;
	public int smallChunks = 64;
	public int mediumChunks = 192;
	public int largeChunks = 320;

	// Relative chance of each outcome. They do not need to add up to 100.
	public int tinyChance = 10;
	public int smallChance = 40;
	public int mediumChance = 30;
	public int largeChance = 10;
	public int noneChance = 10;

	// Open water between neighbouring islands, in blocks.
	public int minDistance = 600;
	public int maxDistance = 1500;

	/** How irregular coastlines are, as a percentage of the island radius. */
	public int coastRoughness = 25;

	/** The kind of island the player spawns on. */
	public IslandKind spawnIsland = IslandKind.MEDIUM;

	public IslandSettings copy() {
		return GSON.fromJson(GSON.toJson(this), IslandSettings.class).sanitize();
	}

	/**
	 * Clamps every value into a usable range so that a hand-edited file can never break generation.
	 */
	public IslandSettings sanitize() {
		tinyMinChunks = clamp(tinyMinChunks, 1, MAX_SIZE_CHUNKS);
		tinyMaxChunks = clamp(tinyMaxChunks, tinyMinChunks, MAX_SIZE_CHUNKS);
		smallChunks = clamp(smallChunks, 1, MAX_SIZE_CHUNKS);
		mediumChunks = clamp(mediumChunks, 1, MAX_SIZE_CHUNKS);
		largeChunks = clamp(largeChunks, 1, MAX_SIZE_CHUNKS);

		tinyChance = clamp(tinyChance, 0, 1000);
		smallChance = clamp(smallChance, 0, 1000);
		mediumChance = clamp(mediumChance, 0, 1000);
		largeChance = clamp(largeChance, 0, 1000);
		noneChance = clamp(noneChance, 0, 1000);
		if (tinyChance + smallChance + mediumChance + largeChance == 0) {
			// At least one real island type must be possible, otherwise the world is only water.
			smallChance = 1;
		}

		minDistance = clamp(minDistance, 32, MAX_DISTANCE);
		maxDistance = clamp(maxDistance, minDistance, MAX_DISTANCE);
		coastRoughness = clamp(coastRoughness, 0, 40);

		if (spawnIsland == null || spawnIsland == IslandKind.NONE) {
			spawnIsland = IslandKind.MEDIUM;
		}
		return this;
	}

	public int chanceOf(IslandKind kind) {
		return switch (kind) {
			case TINY -> tinyChance;
			case SMALL -> smallChance;
			case MEDIUM -> mediumChance;
			case LARGE -> largeChance;
			case NONE -> noneChance;
		};
	}

	/**
	 * Reads settings from a JSON file. Missing or broken files fall back to the defaults.
	 */
	public static IslandSettings read(Path file) {
		if (Files.isRegularFile(file)) {
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				IslandSettings settings = GSON.fromJson(reader, IslandSettings.class);
				if (settings != null) {
					return settings.sanitize();
				}
			} catch (IOException | JsonParseException e) {
				LegacyIslands.LOGGER.error("Could not read {}, using default values", file, e);
			}
		}
		return new IslandSettings();
	}

	public void write(Path file) {
		try {
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(this, writer);
			}
		} catch (IOException e) {
			LegacyIslands.LOGGER.error("Could not write {}", file, e);
		}
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}
}
