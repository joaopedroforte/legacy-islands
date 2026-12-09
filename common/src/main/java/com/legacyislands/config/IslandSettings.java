package com.legacyislands.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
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

	/** Bumped whenever the meaning of the options changes, so old config files are reset once. */
	public static final int CURRENT_VERSION = 3;
	/** Upper limit for the island size, in chunks. */
	public static final int MAX_SIZE_CHUNKS = 1024;
	/** Upper limit for the distance between islands, in blocks. */
	public static final int MAX_DISTANCE = 16384;

	public int configVersion = CURRENT_VERSION;

	/** Width of every island, in chunks. Islands are square. */
	public int islandSizeChunks = 10;

	// Open water between neighbouring islands, in blocks, measured from edge to edge.
	public int minDistance = 150;
	public int maxDistance = 300;

	/** How much the square edges wobble, as a percentage of half the island width. */
	public int coastRoughness = 4;

	public IslandSettings copy() {
		return GSON.fromJson(GSON.toJson(this), IslandSettings.class).sanitize();
	}

	/**
	 * Clamps every value into a usable range so that a hand-edited file can never break generation.
	 */
	public IslandSettings sanitize() {
		configVersion = CURRENT_VERSION;
		islandSizeChunks = clamp(islandSizeChunks, 1, MAX_SIZE_CHUNKS);
		minDistance = clamp(minDistance, 16, MAX_DISTANCE);
		maxDistance = clamp(maxDistance, minDistance, MAX_DISTANCE);
		coastRoughness = clamp(coastRoughness, 0, 20);
		return this;
	}

	/**
	 * Reads settings from a JSON file. Missing or broken files fall back to the defaults.
	 *
	 * @param resetOutdated when true, a file written by an older version of the mod is replaced by
	 *                      the defaults. Used for the global config; world files are always kept.
	 */
	public static IslandSettings read(Path file, boolean resetOutdated) {
		if (Files.isRegularFile(file)) {
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				JsonElement json = JsonParser.parseReader(reader);
				if (resetOutdated && isOutdated(json)) {
					LegacyIslands.LOGGER.info("{} was written by an older version and has been reset to the new defaults", file);
					return new IslandSettings();
				}
				IslandSettings settings = GSON.fromJson(json, IslandSettings.class);
				if (settings != null) {
					return settings.sanitize();
				}
			} catch (IOException | JsonParseException | IllegalStateException e) {
				LegacyIslands.LOGGER.error("Could not read {}, using default values", file, e);
			}
		}
		return new IslandSettings();
	}

	private static boolean isOutdated(JsonElement json) {
		if (!(json instanceof JsonObject object) || !object.has("configVersion")) {
			return true;
		}
		return object.get("configVersion").getAsInt() < CURRENT_VERSION;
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
