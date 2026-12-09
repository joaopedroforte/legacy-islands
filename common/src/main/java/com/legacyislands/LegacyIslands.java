package com.legacyislands;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared constants used by both the Fabric and the NeoForge entry points.
 */
public final class LegacyIslands {
	public static final String MOD_ID = "legacy_islands";
	public static final String MOD_NAME = "Legacy Islands";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_NAME);

	/**
	 * Noise settings used by the Legacy Islands world type. They are identical to the vanilla
	 * overworld settings; the key itself is what tells the mod that a world should become islands.
	 */
	public static final ResourceKey<NoiseGeneratorSettings> ISLAND_NOISE_SETTINGS =
		ResourceKey.create(Registries.NOISE_SETTINGS, id("overworld"));

	/** The world type shown as "Legacy Islands" on the world creation screen. */
	public static final ResourceKey<WorldPreset> ISLAND_PRESET =
		ResourceKey.create(Registries.WORLD_PRESET, id("islands"));

	private LegacyIslands() {
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
