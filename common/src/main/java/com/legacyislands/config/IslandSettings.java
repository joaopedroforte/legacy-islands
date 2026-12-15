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

	/**
	 * Bumped whenever the meaning of the options changes, so old config files are reset once.
	 * Adding new options does not need a bump: missing options simply take their defaults.
	 */
	public static final int CURRENT_VERSION = 4;
	/** Upper limit for the piece size, in chunks. */
	public static final int MAX_SIZE_CHUNKS = 1024;
	/** Upper limit for the number of pieces in one island. */
	public static final int MAX_ISLAND_PIECES = 16;
	/** Upper limit for the land amount, in percent. Pieces of different islands never touch, so more does not fit. */
	public static final int MAX_LAND_PERCENT = 30;
	/** Upper limit for the islet width, in chunks. */
	public static final int MAX_ISLET_CHUNKS = 16;

	public int configVersion = CURRENT_VERSION;

	// Main islands.

	/** Width of one square island piece, in chunks. The ocean is a grid of cells of this size. */
	public int islandSizeChunks = 10;

	/** Largest island, in pieces. */
	public int maxIslandPieces = 5;

	/** Size of the island players spawn on, in pieces. */
	public int spawnIslandPieces = 5;

	/** How tall island terrain can get, as a percentage of normal inland terrain. */
	public int islandHeight = 100;

	/** How much the coast wobbles, as a percentage of half the piece width. */
	public int coastRoughness = 4;

	/**
	 * How natural the coast outline is, in percent: rounded corners and gentle bends instead of
	 * straight square edges. Worlds created before this option existed keep 0 (square coasts).
	 */
	public int coastShape = 60;

	/** Width of the underwater slope from the beach down to the sea floor, in blocks. */
	public int shoreSlope = 12;

	// How often each island size is picked. Only the ratio between the three values matters.

	public int onePieceWeight = 8;
	public int twoPieceWeight = 6;
	/** Weight of each larger size, from three pieces up to the largest island. */
	public int largerWeight = 1;

	// World.

	/** Share of the grid cells that are land, in percent. */
	public int landPercent = 13;

	/** Whether vanilla mushroom fields may appear far out in the open sea. */
	public boolean mushroomFields = true;

	// Islets: small islands in the open sea between the main islands.

	/** Chance for each open sea cell to hold an islet, in percent. */
	public int isletPercent = 30;

	// Width range of an islet, in chunks. Each side is picked separately.
	public int isletMinChunks = 1;
	public int isletMaxChunks = 5;

	/** How tall islet terrain can get, as a percentage of normal inland terrain. */
	public int isletHeight = 25;

	public IslandSettings copy() {
		return GSON.fromJson(GSON.toJson(this), IslandSettings.class).sanitize();
	}

	/**
	 * Clamps every value into a usable range so that a hand-edited file can never break generation.
	 */
	public IslandSettings sanitize() {
		configVersion = CURRENT_VERSION;
		islandSizeChunks = clamp(islandSizeChunks, 1, MAX_SIZE_CHUNKS);
		maxIslandPieces = clamp(maxIslandPieces, 1, MAX_ISLAND_PIECES);
		spawnIslandPieces = clamp(spawnIslandPieces, 1, MAX_ISLAND_PIECES);
		islandHeight = clamp(islandHeight, 0, 100);
		coastRoughness = clamp(coastRoughness, 0, 20);
		coastShape = clamp(coastShape, 0, 100);
		shoreSlope = clamp(shoreSlope, 2, 64);
		onePieceWeight = clamp(onePieceWeight, 0, 100);
		twoPieceWeight = clamp(twoPieceWeight, 0, 100);
		largerWeight = clamp(largerWeight, 0, 100);
		if (onePieceWeight + twoPieceWeight + largerWeight == 0) {
			onePieceWeight = 1;
		}
		landPercent = clamp(landPercent, 1, MAX_LAND_PERCENT);
		isletPercent = clamp(isletPercent, 0, 100);
		isletMinChunks = clamp(isletMinChunks, 1, MAX_ISLET_CHUNKS);
		isletMaxChunks = clamp(isletMaxChunks, isletMinChunks, MAX_ISLET_CHUNKS);
		isletHeight = clamp(isletHeight, 0, 100);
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
					// Worlds created before natural coasts existed keep their square coasts, so newly
					// generated chunks match the terrain that is already there.
					if (!resetOutdated && json instanceof JsonObject object && !object.has("coastShape")) {
						settings.coastShape = 0;
					}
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
