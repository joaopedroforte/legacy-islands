package com.legacyislands;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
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
	 * Noise settings used by worlds made with the former Legacy Islands world type. They are
	 * identical to the vanilla overworld settings and are kept so those worlds still load; the key
	 * tells the mod that such a world is made of islands.
	 */
	public static final ResourceKey<NoiseGeneratorSettings> ISLAND_NOISE_SETTINGS =
		ResourceKey.create(Registries.NOISE_SETTINGS, id("overworld"));

	private LegacyIslands() {
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
