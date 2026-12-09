package com.legacyislands.config;

import java.nio.file.Path;

/**
 * Holds the global config file (config/legacy_islands.json).
 *
 * <p>These values are the defaults for newly created worlds. Each loader calls {@link #init}
 * once at startup with its own config directory.
 */
public final class LegacyIslandsConfig {
	private static Path file = Path.of("config", "legacy_islands.json");
	private static IslandSettings current = new IslandSettings();

	private LegacyIslandsConfig() {
	}

	public static synchronized void init(Path configDirectory) {
		file = configDirectory.resolve("legacy_islands.json");
		current = IslandSettings.read(file, true);
		// Write the file back so new options always appear in it.
		current.write(file);
	}

	/** Returns a copy, so callers can never modify the active settings by accident. */
	public static synchronized IslandSettings get() {
		return current.copy();
	}

	public static synchronized void save(IslandSettings settings) {
		current = settings.copy();
		current.write(file);
	}
}
