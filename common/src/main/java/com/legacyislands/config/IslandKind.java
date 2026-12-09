package com.legacyislands.config;

/**
 * The possible outcomes when the generator decides what to place in a free spot of the ocean.
 */
public enum IslandKind {
	TINY,
	SMALL,
	MEDIUM,
	LARGE,
	/** Nothing is generated; the spot stays open ocean. */
	NONE;

	/** Kinds that represent a real island and can therefore be used as the spawn island. */
	public static final IslandKind[] SPAWNABLE = {TINY, SMALL, MEDIUM, LARGE};

	public String translationKey() {
		return "legacy_islands.island_kind." + name().toLowerCase(java.util.Locale.ROOT);
	}
}
